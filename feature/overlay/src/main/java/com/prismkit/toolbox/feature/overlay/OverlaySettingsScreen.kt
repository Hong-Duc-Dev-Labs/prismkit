package com.prismkit.toolbox.feature.overlay

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Waves
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.prismkit.toolbox.core.ui.R as CoreUiR
import com.prismkit.toolbox.feature.overlay.metrics.OverlayMetrics
import com.prismkit.toolbox.feature.overlay.service.OverlayTelemetryPill
import com.prismkit.toolbox.model.PrivilegeMode
import com.prismkit.toolbox.privilege.StandardPrivilegeProvider
import com.prismkit.toolbox.ui.components.PullTitleHeader
import com.prismkit.toolbox.ui.components.rememberPullTitleHeaderState
import com.prismkit.toolbox.ui.core.cards.FeatureCard
import com.prismkit.toolbox.ui.core.cards.PermissionCard
import com.prismkit.toolbox.ui.core.cards.SettingsItem
import com.prismkit.toolbox.ui.core.containers.RoundedCardContainer
import com.prismkit.toolbox.ui.core.sliders.ExpressiveSlider
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun OverlaySettingsScreen(
    viewModel: OverlayViewModel,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val feedback by viewModel.feedback.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val headerState = rememberPullTitleHeaderState()
    val listState = rememberLazyListState()
    var previewCompact by remember { mutableStateOf(false) }
    var askedNotificationPermission by rememberSaveable { mutableStateOf(false) }

    val notificationPermissionLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission(),
        ) { _ ->
            askedNotificationPermission = true
            viewModel.setOverlayEnabled(true)
        }

    DisposableEffect(lifecycleOwner) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    viewModel.refreshState()
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val feedbackText =
        feedback?.let { item ->
            stringResource(overlayFeedbackRes(item))
        }

    LaunchedEffect(feedback, feedbackText) {
        val msg = feedbackText ?: return@LaunchedEffect
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        viewModel.consumeFeedback()
    }

    fun requestStartOverlay() {
        if (!askedNotificationPermission &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            askedNotificationPermission = true
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            viewModel.setOverlayEnabled(true)
        }
    }

    fun openOverlayPermissionSettings() {
        launchSettingsIntent(
            context = context,
            intent = StandardPrivilegeProvider.createManageOverlayPermissionIntent(context),
        )
    }

    val activeModeLabel =
        when (uiState.privilegeStatus.activeMode) {
            PrivilegeMode.ROOT -> stringResource(CoreUiR.string.device_privilege_root)
            PrivilegeMode.SHIZUKU -> stringResource(CoreUiR.string.device_privilege_shizuku)
            PrivilegeMode.STANDARD -> stringResource(CoreUiR.string.device_privilege_standard)
        }

    val warningText =
        when {
            uiState.runtimeState.isRunning ->
                OverlayViewModel.formatWarningSummary(
                    context,
                    uiState.runtimeState.latestMetrics.relevantWarningsFor(uiState.config),
                )
            uiState.privilegeStatus.activeMode == PrivilegeMode.STANDARD ->
                stringResource(R.string.overlay_backend_standard_hint)
            else -> null
        }

    val previewMetrics =
        if (uiState.runtimeState.isRunning) {
            uiState.runtimeState.latestMetrics
        } else {
            OverlayMetrics(
                fps = if (uiState.privilegeStatus.activeMode == PrivilegeMode.STANDARD) null else 60f,
                cpuUsagePercent = 34f,
                cpuFreqMhz = 2314,
                tempCelsius = 38.2f,
                source = uiState.privilegeStatus.activeMode,
            )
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
                title = stringResource(R.string.overlay_title),
                caption = stringResource(R.string.overlay_caption),
                state = headerState,
            )
        }

        if (!uiState.hasOverlayPermission) {
            item {
                val canPrivilegedGrant =
                    uiState.privilegeStatus.rootGranted || uiState.privilegeStatus.shizukuAuthorized
                val privilegedLabel =
                    if (uiState.privilegeStatus.rootGranted) {
                        stringResource(R.string.overlay_perm_action_grant_root)
                    } else {
                        stringResource(R.string.overlay_perm_action_grant_shizuku)
                    }
                RoundedCardContainer(title = stringResource(R.string.overlay_group_permission)) {
                    PermissionCard(
                        icon = Icons.Rounded.Layers,
                        title = stringResource(R.string.overlay_perm_title),
                        description = stringResource(R.string.overlay_perm_desc),
                        dependentFeatures =
                            listOf(
                                stringResource(R.string.overlay_perm_dep_pill),
                                stringResource(R.string.overlay_perm_dep_drag),
                            ),
                        isGranted = false,
                        actionLabel = stringResource(R.string.overlay_perm_action_open_settings),
                        onActionClick = { openOverlayPermissionSettings() },
                        shizukuActionLabel = if (canPrivilegedGrant) privilegedLabel else null,
                        shizukuActionEnabled = canPrivilegedGrant,
                        onShizukuActionClick =
                            if (canPrivilegedGrant) {
                                { viewModel.grantOverlayViaPrivileged() }
                            } else {
                                null
                            },
                    )
                }
            }
        }

        item {
            RoundedCardContainer(title = stringResource(R.string.overlay_group_preview)) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.extraSmall)
                            .background(MaterialTheme.colorScheme.surfaceBright)
                            .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 104.dp)
                                .clip(MaterialTheme.shapes.medium)
                                .background(
                                    Brush.linearGradient(
                                        colors =
                                            listOf(
                                                Color(0xFF141824),
                                                Color(0xFF1F2937),
                                                Color(0xFF111827),
                                            ),
                                    ),
                                ).clickable { previewCompact = !previewCompact }
                                .padding(16.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        OverlayTelemetryPill(
                            metrics = previewMetrics,
                            config = uiState.config,
                            compact = previewCompact,
                        )
                    }
                    Text(
                        text =
                            if (uiState.runtimeState.isRunning) {
                                stringResource(R.string.overlay_preview_live_hint)
                            } else {
                                stringResource(R.string.overlay_preview_sample_hint)
                            },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        item {
            RoundedCardContainer(title = stringResource(R.string.overlay_group_control)) {
                val masterDesc =
                    when {
                        !uiState.hasOverlayPermission -> stringResource(R.string.overlay_master_desc_permission)
                        uiState.runtimeState.isRunning && uiState.runtimeState.isHidden ->
                            stringResource(R.string.overlay_master_desc_hidden)
                        uiState.runtimeState.isRunning ->
                            stringResource(R.string.overlay_master_desc_running)
                        else -> stringResource(R.string.overlay_master_desc_stopped)
                    }
                fun setOverlayRunning(enabled: Boolean) {
                    if (enabled) requestStartOverlay() else viewModel.setOverlayEnabled(false)
                }

                FeatureCard(
                    title = stringResource(R.string.overlay_master_title),
                    description = masterDesc,
                    icon = Icons.Rounded.Speed,
                    isEnabled = uiState.runtimeState.isRunning,
                    isToggleEnabled = uiState.hasOverlayPermission,
                    onToggle = ::setOverlayRunning,
                    onClick = {
                        if (uiState.hasOverlayPermission) {
                            setOverlayRunning(!uiState.runtimeState.isRunning)
                        } else {
                            openOverlayPermissionSettings()
                        }
                    },
                    onDisabledToggleClick = { openOverlayPermissionSettings() },
                    hasMoreSettings = false,
                )

                if (uiState.runtimeState.isRunning) {
                    SettingsItem(
                        title =
                            if (uiState.runtimeState.isHidden) {
                                stringResource(R.string.overlay_visibility_show_title)
                            } else {
                                stringResource(R.string.overlay_visibility_hide_title)
                            },
                        description = stringResource(R.string.overlay_visibility_desc),
                        icon =
                            if (uiState.runtimeState.isHidden) {
                                Icons.Rounded.Visibility
                            } else {
                                Icons.Rounded.VisibilityOff
                            },
                        showChevron = false,
                        onClick = viewModel::toggleVisibility,
                    )
                }

                SettingsItem(
                    title = stringResource(R.string.overlay_backend_title),
                    description =
                        warningText
                            ?: uiState.runtimeState.lastError
                            ?: stringResource(R.string.overlay_backend_desc_healthy),
                    valueText = activeModeLabel,
                    icon = Icons.Rounded.Tune,
                    showChevron = false,
                )
            }
        }

        item {
            RoundedCardContainer(title = stringResource(R.string.overlay_group_metrics)) {
                FeatureCard(
                    title = stringResource(R.string.overlay_metric_fps_title),
                    description = stringResource(R.string.overlay_metric_fps_desc),
                    icon = Icons.Rounded.Waves,
                    isEnabled = uiState.config.showFps,
                    onToggle = viewModel::setShowFps,
                    onClick = { viewModel.setShowFps(!uiState.config.showFps) },
                    hasMoreSettings = false,
                )
                FeatureCard(
                    title = stringResource(R.string.overlay_metric_cpu_usage_title),
                    description = stringResource(R.string.overlay_metric_cpu_usage_desc),
                    icon = Icons.Rounded.Memory,
                    isEnabled = uiState.config.showCpuUsage,
                    onToggle = viewModel::setShowCpuUsage,
                    onClick = { viewModel.setShowCpuUsage(!uiState.config.showCpuUsage) },
                    hasMoreSettings = false,
                )
                FeatureCard(
                    title = stringResource(R.string.overlay_metric_cpu_freq_title),
                    description = stringResource(R.string.overlay_metric_cpu_freq_desc),
                    icon = Icons.Rounded.Speed,
                    isEnabled = uiState.config.showCpuFreq,
                    onToggle = viewModel::setShowCpuFreq,
                    onClick = { viewModel.setShowCpuFreq(!uiState.config.showCpuFreq) },
                    hasMoreSettings = false,
                )
                FeatureCard(
                    title = stringResource(R.string.overlay_metric_temp_title),
                    description = stringResource(R.string.overlay_metric_temp_desc),
                    icon = Icons.Rounded.Thermostat,
                    isEnabled = uiState.config.showTemp,
                    onToggle = viewModel::setShowTemp,
                    onClick = { viewModel.setShowTemp(!uiState.config.showTemp) },
                    hasMoreSettings = false,
                )
            }
        }

        item {
            RoundedCardContainer(title = stringResource(R.string.overlay_group_appearance)) {
                ExpressiveSlider(
                    label = stringResource(R.string.overlay_slider_interval),
                    value = uiState.config.refreshIntervalMs.toFloat(),
                    range =
                        OverlayConfig.MIN_REFRESH_INTERVAL_MS.toFloat()..
                            OverlayConfig.MAX_REFRESH_INTERVAL_MS.toFloat(),
                    step = 50f,
                    valueFormatted = "${uiState.config.refreshIntervalMs} ms",
                    onValueChange = viewModel::setRefreshIntervalMs,
                )

                ExpressiveSlider(
                    label = stringResource(R.string.overlay_slider_opacity),
                    value = uiState.config.opacity,
                    range = OverlayConfig.MIN_OPACITY..OverlayConfig.MAX_OPACITY,
                    step = 0.05f,
                    valueFormatted = "${(uiState.config.opacity * 100f).roundToInt()}%",
                    onValueChange = viewModel::setOpacity,
                )

                ExpressiveSlider(
                    label = stringResource(R.string.overlay_slider_scale),
                    value = uiState.config.scale,
                    range = OverlayConfig.MIN_SCALE..OverlayConfig.MAX_SCALE,
                    step = 0.05f,
                    valueFormatted = String.format(Locale.US, "%.2f×", uiState.config.scale),
                    onValueChange = viewModel::setScale,
                )

                SettingsItem(
                    title = stringResource(R.string.overlay_reset_appearance_title),
                    description = stringResource(R.string.overlay_reset_appearance_desc),
                    icon = Icons.Rounded.RestartAlt,
                    showChevron = false,
                    onClick = viewModel::resetAppearance,
                )
            }
        }
    }
}

private fun overlayFeedbackRes(feedback: OverlayFeedback): Int =
    when (feedback) {
        OverlayFeedback.OVERLAY_STARTED -> R.string.overlay_feedback_started
        OverlayFeedback.OVERLAY_STOPPED -> R.string.overlay_feedback_stopped
        OverlayFeedback.OVERLAY_PERMISSION_REQUIRED -> R.string.overlay_feedback_permission_required
        OverlayFeedback.OVERLAY_GRANTED -> R.string.overlay_feedback_granted
        OverlayFeedback.ACTION_FAILED -> R.string.overlay_feedback_action_failed
        OverlayFeedback.APPEARANCE_RESET -> R.string.overlay_feedback_appearance_reset
    }

private fun launchSettingsIntent(
    context: Context,
    intent: Intent,
) {
    val launched = runCatching { context.startActivity(intent) }.isSuccess
    if (!launched) {
        runCatching {
            context.startActivity(StandardPrivilegeProvider.createAppDetailsIntent(context))
        }.onFailure {
            Toast.makeText(context, context.getString(R.string.overlay_intent_unavailable), Toast.LENGTH_SHORT).show()
        }
    }
}
