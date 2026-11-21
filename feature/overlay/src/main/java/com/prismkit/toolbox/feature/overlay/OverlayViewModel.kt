package com.prismkit.toolbox.feature.overlay

import android.content.Context
import android.provider.Settings
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.prismkit.toolbox.feature.overlay.metrics.OverlayMetricWarnings
import com.prismkit.toolbox.feature.overlay.service.FpsCpuOverlayService
import com.prismkit.toolbox.model.PrivilegeStatus
import com.prismkit.toolbox.privilege.PrivilegeManager
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class OverlayFeedback {
    OVERLAY_STARTED,
    OVERLAY_STOPPED,
    OVERLAY_PERMISSION_REQUIRED,
    OVERLAY_GRANTED,
    ACTION_FAILED,
    APPEARANCE_RESET,
}

data class OverlayUiState(
    val config: OverlayConfig = OverlayConfig(),
    val runtimeState: OverlayRuntimeState = OverlayRuntimeState(),
    val privilegeStatus: PrivilegeStatus = PrivilegeStatus(),
    val hasOverlayPermission: Boolean = false,
)

class OverlayViewModel(
    private val appContext: Context,
    private val privilegeManager: PrivilegeManager,
    private val configStore: OverlayConfigStore = OverlayConfigStore(appContext),
) : ViewModel() {
    private val hasOverlayPermission = MutableStateFlow(checkOverlayPermission())
    private val _feedback = MutableStateFlow<OverlayFeedback?>(null)
    val feedback: StateFlow<OverlayFeedback?> = _feedback.asStateFlow()

    init {
        OverlaySessionHolder.ensureLoaded(appContext)
    }

    val uiState: StateFlow<OverlayUiState> =
        combine(
            OverlaySessionHolder.config,
            OverlaySessionHolder.runtimeState,
            privilegeManager.status,
            hasOverlayPermission,
        ) { config, runtime, privStatus, overlayPerm ->
            OverlayUiState(
                config = config,
                runtimeState = runtime,
                privilegeStatus = privStatus,
                hasOverlayPermission = overlayPerm,
            )
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue =
                OverlayUiState(
                    config = OverlaySessionHolder.config.value,
                    runtimeState = OverlaySessionHolder.runtimeState.value,
                    privilegeStatus = privilegeManager.status.value,
                    hasOverlayPermission = hasOverlayPermission.value,
                ),
        )

    fun refreshState() {
        hasOverlayPermission.value = checkOverlayPermission()
        viewModelScope.launch {
            privilegeManager.refreshStatus()
        }
    }

    fun setOverlayEnabled(enabled: Boolean) {
        val permitted = checkOverlayPermission()
        hasOverlayPermission.value = permitted
        if (enabled && !permitted) {
            _feedback.value = OverlayFeedback.OVERLAY_PERMISSION_REQUIRED
            return
        }
        if (enabled) {
            FpsCpuOverlayService.startOverlay(appContext)
            _feedback.value = OverlayFeedback.OVERLAY_STARTED
        } else {
            FpsCpuOverlayService.stopOverlay(appContext)
            _feedback.value = OverlayFeedback.OVERLAY_STOPPED
        }
    }

    fun toggleVisibility() {
        if (!OverlaySessionHolder.runtimeState.value.isRunning) return
        FpsCpuOverlayService.toggleVisibility(appContext)
    }

    fun grantOverlayViaPrivileged() {
        viewModelScope.launch {
            val result = privilegeManager.grantAppPermission("android.permission.SYSTEM_ALERT_WINDOW")
            hasOverlayPermission.value = checkOverlayPermission()
            _feedback.value =
                if (result.isSuccess && hasOverlayPermission.value) {
                    OverlayFeedback.OVERLAY_GRANTED
                } else {
                    OverlayFeedback.ACTION_FAILED
                }
        }
    }

    fun setShowFps(enabled: Boolean) {
        configStore.update { it.copy(showFps = enabled) }
    }

    fun setShowCpuUsage(enabled: Boolean) {
        configStore.update { it.copy(showCpuUsage = enabled) }
    }

    fun setShowCpuFreq(enabled: Boolean) {
        configStore.update { it.copy(showCpuFreq = enabled) }
    }

    fun setShowTemp(enabled: Boolean) {
        configStore.update { it.copy(showTemp = enabled) }
    }

    fun setRefreshIntervalMs(intervalMs: Float) {
        val snapped = ((intervalMs / 50f).roundToInt() * 50)
            .coerceIn(OverlayConfig.MIN_REFRESH_INTERVAL_MS, OverlayConfig.MAX_REFRESH_INTERVAL_MS)
        configStore.update { it.copy(refreshIntervalMs = snapped) }
    }

    fun setOpacity(opacity: Float) {
        val snapped = ((opacity * 20f).roundToInt() / 20f)
            .coerceIn(OverlayConfig.MIN_OPACITY, OverlayConfig.MAX_OPACITY)
        configStore.update { it.copy(opacity = snapped) }
    }

    fun setScale(scale: Float) {
        val snapped = ((scale * 20f).roundToInt() / 20f)
            .coerceIn(OverlayConfig.MIN_SCALE, OverlayConfig.MAX_SCALE)
        configStore.update { it.copy(scale = snapped) }
    }

    fun resetAppearance() {
        configStore.update { current ->
            current.copy(
                refreshIntervalMs = OverlayConfig.DEFAULT_REFRESH_INTERVAL_MS,
                opacity = OverlayConfig.DEFAULT_OPACITY,
                scale = OverlayConfig.DEFAULT_SCALE,
                savedX = OverlayConfig.DEFAULT_X,
                savedY = OverlayConfig.DEFAULT_Y,
                snapToRightEdge = false,
            )
        }
        _feedback.value = OverlayFeedback.APPEARANCE_RESET
        if (OverlaySessionHolder.runtimeState.value.isRunning) {
            FpsCpuOverlayService.resetPosition(appContext)
        }
    }

    fun consumeFeedback() {
        _feedback.value = null
    }

    private fun checkOverlayPermission(): Boolean =
        runCatching { Settings.canDrawOverlays(appContext) }.getOrDefault(false)

    companion object {
        fun formatWarningSummary(
            context: Context,
            warnings: List<String>,
        ): String? {
            if (warnings.isEmpty()) return null
            val labels =
                warnings.mapNotNull { warning ->
                    when (warning) {
                        OverlayMetricWarnings.SURFACE_FLINGER_UNAVAILABLE ->
                            context.getString(R.string.overlay_warn_sf_unavailable)
                        OverlayMetricWarnings.THERMAL_DENIED ->
                            context.getString(R.string.overlay_warn_thermal_denied)
                        OverlayMetricWarnings.CPU_FREQ_DENIED ->
                            context.getString(R.string.overlay_warn_cpufreq_denied)
                        OverlayMetricWarnings.PROC_STAT_DENIED ->
                            context.getString(R.string.overlay_warn_procstat_denied)
                        OverlayMetricWarnings.PRIVILEGE_REQUIRED ->
                            context.getString(R.string.overlay_warn_privilege_required)
                        OverlayMetricWarnings.BACKEND_ERROR ->
                            context.getString(R.string.overlay_warn_backend_error)
                        else -> null
                    }
                }.distinct()
            return labels.takeIf { it.isNotEmpty() }?.joinToString(" · ")
        }
    }
}

class OverlayViewModelFactory(
    private val appContext: Context,
    private val privilegeManager: PrivilegeManager,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T =
        OverlayViewModel(
            appContext = appContext.applicationContext,
            privilegeManager = privilegeManager,
        ) as T
}
