package com.prismkit.toolbox.feature.overlay

import android.content.Context
import androidx.core.content.edit
import com.prismkit.toolbox.feature.overlay.metrics.OverlayMetricWarnings
import com.prismkit.toolbox.feature.overlay.metrics.OverlayMetrics
import com.prismkit.toolbox.model.PrivilegeMode
import com.prismkit.toolbox.privilege.PrivilegeManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

interface OverlayDependencyProvider {
    val privilegeManager: PrivilegeManager
}

data class OverlayConfig(
    val showFps: Boolean = true,
    val showCpuUsage: Boolean = true,
    val showCpuFreq: Boolean = true,
    val showTemp: Boolean = true,
    val refreshIntervalMs: Int = DEFAULT_REFRESH_INTERVAL_MS,
    val opacity: Float = DEFAULT_OPACITY,
    val scale: Float = DEFAULT_SCALE,
    val savedX: Int = DEFAULT_X,
    val savedY: Int = DEFAULT_Y,
    val snapToRightEdge: Boolean = false,
) {
    val hasAnyMetricEnabled: Boolean
        get() = showFps || showCpuUsage || showCpuFreq || showTemp

    companion object {
        const val MIN_REFRESH_INTERVAL_MS = 250
        const val MAX_REFRESH_INTERVAL_MS = 2000
        const val DEFAULT_REFRESH_INTERVAL_MS = 500
        const val MIN_OPACITY = 0.35f
        const val MAX_OPACITY = 1.0f
        const val DEFAULT_OPACITY = 0.88f
        const val MIN_SCALE = 0.75f
        const val MAX_SCALE = 1.50f
        const val DEFAULT_SCALE = 1.0f
        const val DEFAULT_X = 24
        const val DEFAULT_Y = 220
    }
}

data class OverlayRuntimeState(
    val isRunning: Boolean = false,
    val isHidden: Boolean = false,
    val isCompact: Boolean = false,
    val activeSource: PrivilegeMode = PrivilegeMode.STANDARD,
    val latestMetrics: OverlayMetrics = OverlayMetrics(),
    val lastError: String? = null,
)

object OverlaySessionHolder {
    private val _config = MutableStateFlow(OverlayConfig())
    val config: StateFlow<OverlayConfig> = _config.asStateFlow()

    private val _runtimeState = MutableStateFlow(OverlayRuntimeState())
    val runtimeState: StateFlow<OverlayRuntimeState> = _runtimeState.asStateFlow()

    @Volatile
    private var loadedFromStore = false

    fun ensureLoaded(context: Context): OverlayConfig {
        if (!loadedFromStore) {
            synchronized(this) {
                if (!loadedFromStore) {
                    val loaded = OverlayConfigStore(context).read()
                    _config.value = loaded
                    loadedFromStore = true
                }
            }
        }
        return _config.value
    }

    internal fun setConfig(config: OverlayConfig) {
        loadedFromStore = true
        _config.value = config
    }

    internal fun setRunning(
        running: Boolean,
        hidden: Boolean = if (running) _runtimeState.value.isHidden else false,
        source: PrivilegeMode = _runtimeState.value.activeSource,
    ) {
        _runtimeState.update { current ->
            current.copy(
                isRunning = running,
                isHidden = hidden,
                activeSource = source,
                lastError = if (running) null else current.lastError,
            )
        }
    }

    internal fun setHidden(hidden: Boolean) {
        _runtimeState.update { it.copy(isHidden = hidden) }
    }

    internal fun toggleCompact(): Boolean {
        var next = false
        _runtimeState.update { current ->
            next = !current.isCompact
            current.copy(isCompact = next)
        }
        return next
    }

    internal fun updateMetrics(metrics: OverlayMetrics) {
        _runtimeState.update { current ->
            current.copy(
                activeSource = metrics.source,
                latestMetrics = metrics,
            )
        }
    }

    internal fun setError(message: String?) {
        _runtimeState.update { it.copy(lastError = message) }
    }
}

class OverlayConfigStore(
    context: Context,
) {
    private val prefs =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun read(): OverlayConfig =
        sanitize(
            OverlayConfig(
                showFps = prefs.getBoolean(KEY_SHOW_FPS, true),
                showCpuUsage = prefs.getBoolean(KEY_SHOW_CPU_USAGE, true),
                showCpuFreq = prefs.getBoolean(KEY_SHOW_CPU_FREQ, true),
                showTemp = prefs.getBoolean(KEY_SHOW_TEMP, true),
                refreshIntervalMs =
                    prefs.getInt(KEY_REFRESH_INTERVAL_MS, OverlayConfig.DEFAULT_REFRESH_INTERVAL_MS),
                opacity = prefs.getFloat(KEY_OPACITY, OverlayConfig.DEFAULT_OPACITY),
                scale = prefs.getFloat(KEY_SCALE, OverlayConfig.DEFAULT_SCALE),
                savedX = prefs.getInt(KEY_SAVED_X, OverlayConfig.DEFAULT_X),
                savedY = prefs.getInt(KEY_SAVED_Y, OverlayConfig.DEFAULT_Y),
                snapToRightEdge = prefs.getBoolean(KEY_SNAP_RIGHT, false),
            ),
        )

    fun update(transform: (OverlayConfig) -> OverlayConfig): OverlayConfig {
        val next = sanitize(transform(read()))
        prefs.edit {
            putBoolean(KEY_SHOW_FPS, next.showFps)
            putBoolean(KEY_SHOW_CPU_USAGE, next.showCpuUsage)
            putBoolean(KEY_SHOW_CPU_FREQ, next.showCpuFreq)
            putBoolean(KEY_SHOW_TEMP, next.showTemp)
            putInt(KEY_REFRESH_INTERVAL_MS, next.refreshIntervalMs)
            putFloat(KEY_OPACITY, next.opacity)
            putFloat(KEY_SCALE, next.scale)
            putInt(KEY_SAVED_X, next.savedX)
            putInt(KEY_SAVED_Y, next.savedY)
            putBoolean(KEY_SNAP_RIGHT, next.snapToRightEdge)
        }
        OverlaySessionHolder.setConfig(next)
        return next
    }

    fun savePosition(
        x: Int,
        y: Int,
        snapToRightEdge: Boolean,
    ): OverlayConfig =
        update { current ->
            current.copy(
                savedX = x,
                savedY = y,
                snapToRightEdge = snapToRightEdge,
            )
        }

    private fun sanitize(config: OverlayConfig): OverlayConfig =
        config.copy(
            refreshIntervalMs =
                config.refreshIntervalMs.coerceIn(
                    OverlayConfig.MIN_REFRESH_INTERVAL_MS,
                    OverlayConfig.MAX_REFRESH_INTERVAL_MS,
                ),
            opacity = config.opacity.coerceIn(OverlayConfig.MIN_OPACITY, OverlayConfig.MAX_OPACITY),
            scale = config.scale.coerceIn(OverlayConfig.MIN_SCALE, OverlayConfig.MAX_SCALE),
        )

    private companion object {
        const val PREFS_NAME = "prismkit_overlay_prefs"
        const val KEY_SHOW_FPS = "show_fps"
        const val KEY_SHOW_CPU_USAGE = "show_cpu_usage"
        const val KEY_SHOW_CPU_FREQ = "show_cpu_freq"
        const val KEY_SHOW_TEMP = "show_temp"
        const val KEY_REFRESH_INTERVAL_MS = "refresh_interval_ms"
        const val KEY_OPACITY = "opacity"
        const val KEY_SCALE = "scale"
        const val KEY_SAVED_X = "saved_x"
        const val KEY_SAVED_Y = "saved_y"
        const val KEY_SNAP_RIGHT = "snap_right"
    }
}

fun OverlayMetrics.relevantWarningsFor(config: OverlayConfig): List<String> =
    warnings.filter { warning ->
        when (warning) {
            OverlayMetricWarnings.SURFACE_FLINGER_UNAVAILABLE ->
                config.showFps || !config.hasAnyMetricEnabled
            OverlayMetricWarnings.PROC_STAT_DENIED -> config.showCpuUsage
            OverlayMetricWarnings.CPU_FREQ_DENIED -> config.showCpuFreq
            OverlayMetricWarnings.THERMAL_DENIED -> config.showTemp
            else -> true
        }
    }
