package com.prismkit.toolbox.feature.overlay.service

import android.Manifest
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.prismkit.toolbox.feature.overlay.OverlayConfig
import com.prismkit.toolbox.feature.overlay.OverlayConfigStore
import com.prismkit.toolbox.feature.overlay.OverlayDependencyProvider
import com.prismkit.toolbox.feature.overlay.OverlaySessionHolder
import com.prismkit.toolbox.feature.overlay.R
import com.prismkit.toolbox.feature.overlay.metrics.MetricsCollector
import com.prismkit.toolbox.feature.overlay.metrics.MetricsCollectorFactory
import com.prismkit.toolbox.feature.overlay.metrics.OverlayMetrics
import com.prismkit.toolbox.feature.overlay.metrics.StandardMetricsCollector
import com.prismkit.toolbox.model.PrivilegeMode
import com.prismkit.toolbox.privilege.PrivilegeManager
import com.prismkit.toolbox.privilege.SurfaceFlingerLayerSelector
import com.prismkit.toolbox.ui.theme.PrismKitTheme
import com.prismkit.toolbox.utils.HapticUtil
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class FpsCpuOverlayService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val collectorLock = Any()

    private lateinit var configStore: OverlayConfigStore
    private var windowManager: WindowManager? = null
    private var privilegeManager: PrivilegeManager? = null

    private var overlayRoot: OverlayTouchContainer? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private var lifecycleOwner: OverlayLifecycleOwner? = null
    private var snapAnimator: ValueAnimator? = null

    private var samplingJob: Job? = null
    private var activeCollector: MetricsCollector? = null
    private var currentSourceMode: PrivilegeMode = PrivilegeMode.STANDARD
    private var isForegroundStarted = false

    override fun onCreate() {
        super.onCreate()
        configStore = OverlayConfigStore(this)
        OverlaySessionHolder.ensureLoaded(this)
        windowManager = getSystemService(WindowManager::class.java)
        privilegeManager = (applicationContext as? OverlayDependencyProvider)?.privilegeManager
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        ensureNotificationChannel()

        when (intent?.action) {
            ACTION_STOP -> {
                stopOverlayAndSelf()
                return START_NOT_STICKY
            }

            ACTION_TOGGLE_VISIBILITY -> {
                if (!OverlaySessionHolder.runtimeState.value.isRunning) {
                    stopOverlayAndSelf()
                    return START_NOT_STICKY
                }
                val nextHidden = !OverlaySessionHolder.runtimeState.value.isHidden
                if (nextHidden) {
                    hidePill()
                } else {
                    if (!Settings.canDrawOverlays(this)) {
                        OverlaySessionHolder.setError(getString(R.string.overlay_error_permission_missing))
                        stopOverlayAndSelf()
                        return START_NOT_STICKY
                    }
                    showPill()
                }
                return START_NOT_STICKY
            }

            ACTION_START, null -> {
                val initialMode = privilegeManager?.status?.value?.activeMode ?: PrivilegeMode.STANDARD
                currentSourceMode = initialMode
                promoteForeground(isHidden = false)

                if (!Settings.canDrawOverlays(this)) {
                    OverlaySessionHolder.setError(getString(R.string.overlay_error_permission_missing))
                    stopOverlayAndSelf()
                    return START_NOT_STICKY
                }

                if (!attachOverlayView()) {
                    stopOverlayAndSelf()
                    return START_NOT_STICKY
                }

                OverlaySessionHolder.setRunning(running = true, hidden = false, source = initialMode)
                ensureSamplingLoop()
                return START_NOT_STICKY
            }

            ACTION_RESET_POSITION -> {
                applySavedPositionToRunningOverlay()
                return START_NOT_STICKY
            }

            else -> return START_NOT_STICKY
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        snapAnimator?.cancel()
        snapAnimator = null
        val root = overlayRoot ?: return
        root.post {
            val currentRoot = overlayRoot ?: return@post
            val currentParams = overlayParams ?: return@post
            val bounds = computeDragBounds(currentRoot)
            val snapRight = OverlaySessionHolder.config.value.snapToRightEdge
            currentParams.x = if (snapRight) bounds.maxX else bounds.minX
            currentParams.y = currentParams.y.coerceIn(bounds.minY, bounds.maxY)
            runCatching { windowManager?.updateViewLayout(currentRoot, currentParams) }
            configStore.savePosition(currentParams.x, currentParams.y, snapRight)
        }
    }

    override fun onDestroy() {
        cleanupOverlaySession()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun hidePill() {
        OverlaySessionHolder.setHidden(true)
        samplingJob?.cancel()
        samplingJob = null
        detachOverlayView()
        updateNotification(isHidden = true)
    }

    private fun showPill() {
        if (!attachOverlayView()) {
            stopOverlayAndSelf()
            return
        }
        OverlaySessionHolder.setHidden(false)
        ensureSamplingLoop()
        updateNotification(isHidden = false)
    }

    private fun applySavedPositionToRunningOverlay() {
        val root = overlayRoot ?: return
        val params = overlayParams ?: return
        snapAnimator?.cancel()
        snapAnimator = null
        val cfg = OverlaySessionHolder.config.value
        val bounds = computeDragBounds(root)
        params.x = if (cfg.snapToRightEdge) bounds.maxX else bounds.minX
        params.y = cfg.savedY.coerceIn(bounds.minY, bounds.maxY)
        runCatching { windowManager?.updateViewLayout(root, params) }
    }

    private fun stopOverlayAndSelf() {
        cleanupOverlaySession()
        if (isForegroundStarted) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            isForegroundStarted = false
        }
        stopSelf()
    }

    private fun cleanupOverlaySession() {
        samplingJob?.cancel()
        samplingJob = null
        closeActiveCollector()
        detachOverlayView()
        OverlaySessionHolder.setRunning(running = false, hidden = false, source = currentSourceMode)
    }

    // Gravity.LEFT aligns WindowManager x coordinates with physical rawX and left insets across RTL locales.
    @SuppressLint("RtlHardcoded")
    private fun attachOverlayView(): Boolean {
        if (overlayRoot != null) return true
        val wm = windowManager ?: return false
        val config = OverlaySessionHolder.ensureLoaded(this)

        val owner = OverlayLifecycleOwner()
        val root = OverlayTouchContainer(this)
        val composeView =
            ComposeView(this).apply {
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
                setContent {
                    val currentConfig by OverlaySessionHolder.config.collectAsStateWithLifecycle()
                    val runtime by OverlaySessionHolder.runtimeState.collectAsStateWithLifecycle()
                    PrismKitTheme(
                        darkTheme = true,
                        pitchBlackTheme = true,
                        dynamicColor = false,
                    ) {
                        OverlayTelemetryPill(
                            metrics = runtime.latestMetrics,
                            config = currentConfig,
                            compact = runtime.isCompact,
                        )
                    }
                }
            }
        root.addView(composeView)
        owner.attachToView(root)
        owner.moveToResumed()

        val params =
            WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.LEFT
                x = config.savedX
                y = config.savedY
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                title = SurfaceFlingerLayerSelector.OVERLAY_WINDOW_TITLE
            }

        return try {
            wm.addView(root, params)
            overlayRoot = root
            overlayParams = params
            lifecycleOwner = owner

            root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                root.post {
                    val currentRoot = overlayRoot ?: return@post
                    val currentParams = overlayParams ?: return@post
                    if (currentRoot.isUserInteracting || snapAnimator?.isRunning == true) return@post
                    val bounds = computeDragBounds(currentRoot)
                    val targetX =
                        if (OverlaySessionHolder.config.value.snapToRightEdge) {
                            bounds.maxX
                        } else {
                            bounds.minX
                        }
                    val targetY = currentParams.y.coerceIn(bounds.minY, bounds.maxY)
                    if (currentParams.x != targetX || currentParams.y != targetY) {
                        currentParams.x = targetX
                        currentParams.y = targetY
                        runCatching { wm.updateViewLayout(currentRoot, currentParams) }
                    }
                }
            }
            true
        } catch (t: Throwable) {
            OverlaySessionHolder.setError(t.message ?: t.javaClass.simpleName)
            runCatching { wm.removeViewImmediate(root) }
            runCatching { owner.destroy() }
            overlayRoot = null
            overlayParams = null
            lifecycleOwner = null
            false
        }
    }

    private fun detachOverlayView() {
        snapAnimator?.cancel()
        snapAnimator = null

        val root = overlayRoot
        val owner = lifecycleOwner
        overlayRoot = null
        overlayParams = null
        lifecycleOwner = null

        root?.cancelPendingCallbacks()

        try {
            if (root != null) {
                windowManager?.removeViewImmediate(root)
            }
        } catch (_: Throwable) {
            // Window may already be detached during service teardown.
        } finally {
            runCatching { owner?.destroy() }
        }
    }

    private fun ensureSamplingLoop() {
        if (samplingJob?.isActive == true) return
        samplingJob =
            serviceScope.launch {
                val manager = privilegeManager
                var lastPrivilegeRefreshNanos = 0L
                while (isActive) {
                    if (OverlaySessionHolder.runtimeState.value.isHidden) {
                        break
                    }
                    val nowNanos = System.nanoTime()
                    if (manager != null && (lastPrivilegeRefreshNanos == 0L || nowNanos - lastPrivilegeRefreshNanos >= 5_000_000_000L)) {
                        runCatching { manager.refreshStatus() }
                        lastPrivilegeRefreshNanos = nowNanos
                    }
                    val desiredMode = manager?.status?.value?.activeMode ?: PrivilegeMode.STANDARD
                    val collector = getOrCreateCollector(desiredMode, manager)
                    val metrics =
                        try {
                            collector.sample()
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            OverlayMetrics(source = desiredMode)
                        }
                    OverlaySessionHolder.updateMetrics(metrics)
                    val interval =
                        OverlaySessionHolder.config.value.refreshIntervalMs
                            .coerceIn(
                                OverlayConfig.MIN_REFRESH_INTERVAL_MS,
                                OverlayConfig.MAX_REFRESH_INTERVAL_MS,
                            ).toLong()
                    delay(interval)
                }
            }
    }

    private fun getOrCreateCollector(
        desiredMode: PrivilegeMode,
        manager: PrivilegeManager?,
    ): MetricsCollector =
        synchronized(collectorLock) {
            val existing = activeCollector
            if (existing != null && currentSourceMode == desiredMode) {
                return@synchronized existing
            }
            runCatching { existing?.close() }
            val created =
                if (manager != null) {
                    MetricsCollectorFactory.create(desiredMode, manager)
                } else {
                    StandardMetricsCollector()
                }
            currentSourceMode = desiredMode
            activeCollector = created
            created
        }

    private fun closeActiveCollector() {
        synchronized(collectorLock) {
            runCatching { activeCollector?.close() }
            activeCollector = null
        }
    }

    private data class DragBounds(
        val minX: Int,
        val maxX: Int,
        val minY: Int,
        val maxY: Int,
        val screenWidth: Int,
    )

    private fun computeDragBounds(view: OverlayTouchContainer): DragBounds {
        val wm = windowManager
        val edgeMarginPx = (EDGE_MARGIN_DP * resources.displayMetrics.density).roundToInt()
        val viewWidth = view.width.takeIf { it > 0 } ?: view.measuredWidth
        val viewHeight = view.height.takeIf { it > 0 } ?: view.measuredHeight

        if (wm == null) {
            return DragBounds(
                minX = edgeMarginPx,
                maxX = (resources.displayMetrics.widthPixels - viewWidth - edgeMarginPx).coerceAtLeast(edgeMarginPx),
                minY = edgeMarginPx,
                maxY = (resources.displayMetrics.heightPixels - viewHeight - edgeMarginPx).coerceAtLeast(edgeMarginPx),
                screenWidth = resources.displayMetrics.widthPixels,
            )
        }

        val metrics = wm.currentWindowMetrics
        val bounds = metrics.bounds
        val insets =
            metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
            )
        val minX = (insets.left + edgeMarginPx).coerceAtLeast(0)
        val maxX = (bounds.width() - insets.right - viewWidth - edgeMarginPx).coerceAtLeast(minX)
        val minY = (insets.top + edgeMarginPx).coerceAtLeast(0)
        val maxY = (bounds.height() - insets.bottom - viewHeight - edgeMarginPx).coerceAtLeast(minY)
        return DragBounds(
            minX = minX,
            maxX = maxX,
            minY = minY,
            maxY = maxY,
            screenWidth = bounds.width(),
        )
    }

    private fun snapOverlayToEdge(
        view: OverlayTouchContainer,
        params: WindowManager.LayoutParams,
    ) {
        val bounds = computeDragBounds(view)
        val viewWidth = view.width.takeIf { it > 0 } ?: view.measuredWidth
        val centerX = params.x + viewWidth / 2
        val snapRight = centerX >= bounds.screenWidth / 2
        val targetX = if (snapRight) bounds.maxX else bounds.minX
        val clampedY = params.y.coerceIn(bounds.minY, bounds.maxY)
        params.y = clampedY

        snapAnimator?.cancel()
        val startX = params.x
        if (startX == targetX) {
            runCatching { windowManager?.updateViewLayout(view, params) }
            configStore.savePosition(targetX, clampedY, snapRight)
            return
        }

        snapAnimator =
            ValueAnimator.ofInt(startX, targetX).apply {
                duration = SNAP_ANIMATION_MS
                interpolator = DecelerateInterpolator()
                addUpdateListener { anim ->
                    val currentRoot = overlayRoot ?: return@addUpdateListener
                    val currentParams = overlayParams ?: return@addUpdateListener
                    currentParams.x = anim.animatedValue as Int
                    runCatching { windowManager?.updateViewLayout(currentRoot, currentParams) }
                }
                start()
            }
        configStore.savePosition(targetX, clampedY, snapRight)
    }

    private inner class OverlayTouchContainer(
        context: Context,
    ) : FrameLayout(context) {
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        private var downRawX = 0f
        private var downRawY = 0f
        private var startParamX = 0
        private var startParamY = 0
        private var isDragging = false
        private var longPressTriggered = false
        var isUserInteracting = false
            private set

        private val longPressRunnable =
            Runnable {
                if (isUserInteracting && !longPressTriggered) {
                    longPressTriggered = true
                    isUserInteracting = false
                    isDragging = false
                    HapticUtil.performHeavyHaptic(this)
                    hidePill()
                }
            }

        fun cancelPendingCallbacks() {
            mainHandler.removeCallbacks(longPressRunnable)
            isUserInteracting = false
            isDragging = false
            longPressTriggered = false
        }

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            val params = overlayParams ?: return super.dispatchTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    snapAnimator?.cancel()
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startParamX = params.x
                    startParamY = params.y
                    isUserInteracting = true
                    isDragging = false
                    longPressTriggered = false
                    mainHandler.removeCallbacks(longPressRunnable)
                    mainHandler.postDelayed(
                        longPressRunnable,
                        ViewConfiguration.getLongPressTimeout().toLong(),
                    )
                    return true
                }

                MotionEvent.ACTION_MOVE -> {
                    if (longPressTriggered) return true
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!isDragging && hypot(dx, dy) > touchSlop) {
                        isDragging = true
                        mainHandler.removeCallbacks(longPressRunnable)
                    }
                    if (isDragging) {
                        val bounds = computeDragBounds(this)
                        params.x = (startParamX + dx.roundToInt()).coerceIn(bounds.minX, bounds.maxX)
                        params.y = (startParamY + dy.roundToInt()).coerceIn(bounds.minY, bounds.maxY)
                        runCatching { windowManager?.updateViewLayout(this, params) }
                    }
                    return true
                }

                MotionEvent.ACTION_UP -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    if (longPressTriggered) {
                        isUserInteracting = false
                        isDragging = false
                        return true
                    }
                    val wasDragging = isDragging
                    isUserInteracting = false
                    isDragging = false
                    if (wasDragging) {
                        snapOverlayToEdge(this, params)
                    } else {
                        HapticUtil.performVirtualKeyHaptic(this)
                        OverlaySessionHolder.toggleCompact()
                    }
                    return true
                }

                MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    val wasDragging = isDragging
                    val wasInteracting = isUserInteracting
                    isUserInteracting = false
                    isDragging = false
                    if ((wasDragging || wasInteracting) && !longPressTriggered) {
                        snapOverlayToEdge(this, params)
                    }
                    return true
                }
            }
            return super.dispatchTouchEvent(event)
        }
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel =
                NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.overlay_notif_channel_name),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = getString(R.string.overlay_notif_channel_desc)
                }
            manager.createNotificationChannel(channel)
        }
    }

    private fun promoteForeground(isHidden: Boolean) {
        val notification = buildNotification(isHidden)
        val fgType =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            } else {
                0
            }
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification,
            fgType,
        )
        isForegroundStarted = true
    }

    private fun updateNotification(isHidden: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        runCatching {
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, buildNotification(isHidden))
        }
    }

    private fun servicePendingIntent(
        requestCode: Int,
        action: String,
    ): PendingIntent {
        val intent = Intent(this, FpsCpuOverlayService::class.java).setAction(action)
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun buildNotification(isHidden: Boolean): Notification {
        val togglePending = servicePendingIntent(REQ_TOGGLE, ACTION_TOGGLE_VISIBILITY)
        val stopPending = servicePendingIntent(REQ_STOP, ACTION_STOP)

        val bodyRes =
            if (isHidden) {
                R.string.overlay_notif_body_hidden
            } else {
                R.string.overlay_notif_body_active
            }
        val toggleLabelRes =
            if (isHidden) {
                R.string.overlay_notif_action_show
            } else {
                R.string.overlay_notif_action_hide
            }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_info_details)
            .setContentTitle(getString(R.string.overlay_title))
            .setContentText(getString(bodyRes))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(createOpenAppPendingIntent())
            .addAction(0, getString(toggleLabelRes), togglePending)
            .addAction(0, getString(R.string.overlay_notif_action_stop), stopPending)
            .build()
    }

    private fun createOpenAppPendingIntent(): PendingIntent? {
        val launchIntent =
            packageManager.getLaunchIntentForPackage(packageName)?.apply {
                putExtra(EXTRA_OPEN_TOOL, EXTRA_OPEN_TOOL_OVERLAY)
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            } ?: return null
        return PendingIntent.getActivity(
            this,
            REQ_OPEN_APP,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        const val ACTION_START = "com.prismkit.toolbox.feature.overlay.ACTION_START"
        const val ACTION_STOP = "com.prismkit.toolbox.feature.overlay.ACTION_STOP"
        const val ACTION_TOGGLE_VISIBILITY = "com.prismkit.toolbox.feature.overlay.ACTION_TOGGLE_VISIBILITY"
        const val ACTION_RESET_POSITION = "com.prismkit.toolbox.feature.overlay.ACTION_RESET_POSITION"
        const val EXTRA_OPEN_TOOL = "com.prismkit.toolbox.EXTRA_OPEN_TOOL"
        const val EXTRA_OPEN_TOOL_OVERLAY = "overlay"

        private const val CHANNEL_ID = "prismkit_fps_overlay"
        private const val NOTIFICATION_ID = 6001
        private const val REQ_TOGGLE = 6101
        private const val REQ_STOP = 6102
        private const val REQ_OPEN_APP = 6103
        private const val EDGE_MARGIN_DP = 10f
        private const val SNAP_ANIMATION_MS = 220L

        fun startOverlay(context: Context) {
            val intent = Intent(context, FpsCpuOverlayService::class.java).setAction(ACTION_START)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stopOverlay(context: Context) {
            val intent = Intent(context, FpsCpuOverlayService::class.java).setAction(ACTION_STOP)
            context.startService(intent)
        }

        fun toggleVisibility(context: Context) {
            val intent =
                Intent(context, FpsCpuOverlayService::class.java).setAction(ACTION_TOGGLE_VISIBILITY)
            context.startService(intent)
        }

        fun resetPosition(context: Context) {
            val intent =
                Intent(context, FpsCpuOverlayService::class.java).setAction(ACTION_RESET_POSITION)
            context.startService(intent)
        }
    }
}
