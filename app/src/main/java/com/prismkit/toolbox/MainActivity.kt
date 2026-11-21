package com.prismkit.toolbox

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.widget.Toast
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.prismkit.toolbox.feature.home.HomeScreen
import com.prismkit.toolbox.feature.home.HomeViewModel
import com.prismkit.toolbox.feature.home.HomeViewModelFactory
import com.prismkit.toolbox.feature.integrity.IntegrityFixScreen
import com.prismkit.toolbox.feature.integrity.IntegrityFixViewModel
import com.prismkit.toolbox.feature.integrity.IntegrityFixViewModelFactory
import com.prismkit.toolbox.feature.integrity.R as IntegrityR
import com.prismkit.toolbox.feature.integrity.TargetListScreen
import com.prismkit.toolbox.feature.overlay.OverlaySettingsScreen
import com.prismkit.toolbox.feature.overlay.OverlayViewModel
import com.prismkit.toolbox.feature.overlay.OverlayViewModelFactory
import com.prismkit.toolbox.feature.overlay.service.FpsCpuOverlayService
import com.prismkit.toolbox.feature.payload.PayloadDumperScreen
import com.prismkit.toolbox.feature.payload.PayloadDumperViewModel
import com.prismkit.toolbox.feature.payload.PayloadDumperViewModelFactory
import com.prismkit.toolbox.feature.payload.service.PayloadDumpService
import com.prismkit.toolbox.feature.settings.SettingsScreen
import com.prismkit.toolbox.feature.settings.SettingsViewModel
import com.prismkit.toolbox.feature.settings.SettingsViewModelFactory
import com.prismkit.toolbox.feature.settings.ThemeMode
import com.prismkit.toolbox.feature.spoof.FeaturesScreen
import com.prismkit.toolbox.feature.spoof.FeaturesViewModel
import com.prismkit.toolbox.feature.spoof.FeaturesViewModelFactory
import com.prismkit.toolbox.feature.spoof.SpoofingAppScreen
import com.prismkit.toolbox.feature.spoof.SpoofingAppViewModel
import com.prismkit.toolbox.feature.spoof.SpoofingAppViewModelFactory
import com.prismkit.toolbox.ui.ToolDestination
import com.prismkit.toolbox.ui.ToolsScreen
import com.prismkit.toolbox.ui.app.EssentialsAppShell
import com.prismkit.toolbox.ui.app.ShellTab
import com.prismkit.toolbox.ui.theme.PrismKitTheme
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {
    private val prismKitApp: PrismKitApp
        get() = application as PrismKitApp

    private val settingsViewModel: SettingsViewModel by viewModels {
        SettingsViewModelFactory(
            repository = prismKitApp.preferencesRepository,
            privilegeManager = prismKitApp.privilegeManager,
            initialPreferences = prismKitApp.initialPreferences,
        )
    }

    private val homeViewModel: HomeViewModel by viewModels {
        HomeViewModelFactory(
            appContext = prismKitApp,
            privilegeManager = prismKitApp.privilegeManager,
            integrityBackend = prismKitApp.integrityBackend,
            remoteSyncService = prismKitApp.remoteDataSyncService,
            spoofBackend = prismKitApp.spoofBackend,
        )
    }

    private val integrityViewModel: IntegrityFixViewModel by viewModels {
        IntegrityFixViewModelFactory(
            appContext = prismKitApp,
            backend = prismKitApp.integrityBackend,
            remoteSyncService = prismKitApp.remoteDataSyncService,
        )
    }

    private val featuresViewModel: FeaturesViewModel by viewModels {
        FeaturesViewModelFactory(backend = prismKitApp.spoofBackend)
    }

    private val spoofingAppViewModel: SpoofingAppViewModel by viewModels {
        SpoofingAppViewModelFactory(
            appContext = prismKitApp,
            backend = prismKitApp.spoofBackend,
            remoteSyncService = prismKitApp.remoteDataSyncService,
        )
    }

    private val payloadDumperViewModel: PayloadDumperViewModel by viewModels {
        PayloadDumperViewModelFactory(application)
    }

    private val overlayViewModel: OverlayViewModel by viewModels {
        OverlayViewModelFactory(
            appContext = application,
            privilegeManager = prismKitApp.privilegeManager,
        )
    }

    private var requestedTool by mutableStateOf<ToolDestination?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        handleLaunchIntent(intent)

        setContent {
            val prefs by settingsViewModel.preferences.collectAsStateWithLifecycle()
            val darkTheme =
                when (prefs.themeMode) {
                    ThemeMode.SYSTEM -> isSystemInDarkTheme()
                    ThemeMode.LIGHT -> false
                    ThemeMode.DARK -> true
                }

            LaunchedEffect(darkTheme) {
                val barStyle =
                    if (darkTheme) {
                        SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                    }
                enableEdgeToEdge(
                    statusBarStyle = barStyle,
                    navigationBarStyle = barStyle,
                )
            }

            PrismKitTheme(
                darkTheme = darkTheme,
                pitchBlackTheme = prefs.pitchBlackTheme,
                dynamicColor = prefs.dynamicColor,
                accentSeed = prefs.accentSeed,
            ) {
                PrismKitRootShell(
                    homeViewModel = homeViewModel,
                    integrityViewModel = integrityViewModel,
                    featuresViewModel = featuresViewModel,
                    spoofingAppViewModel = spoofingAppViewModel,
                    payloadDumperViewModel = payloadDumperViewModel,
                    overlayViewModel = overlayViewModel,
                    settingsViewModel = settingsViewModel,
                    requestedTool = requestedTool,
                    onConsumeRequestedTool = { requestedTool = null },
                    onCopySpec = { label, value ->
                        copySpecToClipboard(this, label, value)
                    },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleLaunchIntent(intent)
    }

    private fun handleLaunchIntent(intent: Intent?) {
        val safeIntent = intent ?: return
        val target =
            safeIntent.getStringExtra(PayloadDumpService.EXTRA_OPEN_TOOL)
                ?: safeIntent.getStringExtra(FpsCpuOverlayService.EXTRA_OPEN_TOOL)
                ?: return
        when (target) {
            PayloadDumpService.EXTRA_OPEN_TOOL_PAYLOAD -> requestedTool = ToolDestination.PAYLOAD
            FpsCpuOverlayService.EXTRA_OPEN_TOOL_OVERLAY -> requestedTool = ToolDestination.OVERLAY
        }
        safeIntent.removeExtra(PayloadDumpService.EXTRA_OPEN_TOOL)
        safeIntent.removeExtra(FpsCpuOverlayService.EXTRA_OPEN_TOOL)
    }
}

@Composable
private fun PrismKitRootShell(
    homeViewModel: HomeViewModel,
    integrityViewModel: IntegrityFixViewModel,
    featuresViewModel: FeaturesViewModel,
    spoofingAppViewModel: SpoofingAppViewModel,
    payloadDumperViewModel: PayloadDumperViewModel,
    overlayViewModel: OverlayViewModel,
    settingsViewModel: SettingsViewModel,
    requestedTool: ToolDestination?,
    onConsumeRequestedTool: () -> Unit,
    onCopySpec: (label: String, value: String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var activeTool by rememberSaveable { mutableStateOf<ToolDestination?>(null) }
    var spoofAppsOpenedDirectly by rememberSaveable { mutableStateOf(false) }

    val homeUiState by homeViewModel.uiState.collectAsStateWithLifecycle()
    val integrityUiState by integrityViewModel.uiState.collectAsStateWithLifecycle()
    val overlayUiState by overlayViewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(requestedTool) {
        if (requestedTool != null) {
            if (requestedTool == ToolDestination.OVERLAY) {
                overlayViewModel.refreshState()
            }
            activeTool = requestedTool
            onConsumeRequestedTool()
        }
    }

    val homeTitle = stringResource(R.string.tab_home)
    val toolsTitle = stringResource(R.string.tab_tools)
    val settingsTitle = stringResource(R.string.tab_settings)

    val pagerState = rememberPagerState(initialPage = 0, pageCount = { 3 })

    fun openIntegrity() {
        integrityViewModel.refresh(showFeedback = false)
        activeTool = ToolDestination.INTEGRITY
    }

    fun openSpoof() {
        featuresViewModel.refresh(showFeedback = false)
        spoofAppsOpenedDirectly = false
        activeTool = ToolDestination.SPOOF
    }

    fun openSpoofApps(directly: Boolean) {
        spoofingAppViewModel.refresh(showFeedback = false)
        spoofAppsOpenedDirectly = directly
        activeTool = ToolDestination.SPOOF_APPS
    }

    fun openOverlay() {
        overlayViewModel.refreshState()
        activeTool = ToolDestination.OVERLAY
    }

    val effectiveRemoteSyncStatus =
        if (integrityUiState.remoteSyncStatus.lastCheckedEpochMs >= homeUiState.remoteSyncStatus.lastCheckedEpochMs) {
            integrityUiState.remoteSyncStatus
        } else {
            homeUiState.remoteSyncStatus
        }

    val tabs =
        listOf(
            ShellTab(
                title = homeTitle,
                icon = Icons.Rounded.Home,
            ) { padding ->
                HomeScreen(
                    viewModel = homeViewModel,
                    contentPadding = padding,
                    onCopySpec = onCopySpec,
                    onOpenTools = {
                        scope.launch { pagerState.animateScrollToPage(1) }
                    },
                    onOpenIntegrity = { openIntegrity() },
                    onOpenSpoof = { openSpoof() },
                )
            },
            ShellTab(
                title = toolsTitle,
                icon = Icons.Rounded.Build,
            ) { padding ->
                ToolsScreen(
                    contentPadding = padding,
                    remoteSyncStatus = effectiveRemoteSyncStatus,
                    overlayRunning = overlayUiState.runtimeState.isRunning,
                    onSelectTool = { destination ->
                        when (destination) {
                            ToolDestination.INTEGRITY -> openIntegrity()
                            ToolDestination.SPOOF -> openSpoof()
                            ToolDestination.SPOOF_APPS -> openSpoofApps(directly = true)
                            ToolDestination.OVERLAY -> openOverlay()
                            else -> activeTool = destination
                        }
                    },
                )
            },
            ShellTab(
                title = settingsTitle,
                icon = Icons.Rounded.Settings,
            ) { padding ->
                SettingsScreen(
                    viewModel = settingsViewModel,
                    contentPadding = padding,
                )
            },
        )

    val subScreenTitle =
        when (activeTool) {
            ToolDestination.INTEGRITY -> stringResource(R.string.tools_integrity_title)
            ToolDestination.INTEGRITY_TARGETS -> stringResource(IntegrityR.string.targets_title)
            ToolDestination.SPOOF -> stringResource(R.string.tools_features_title)
            ToolDestination.SPOOF_APPS -> stringResource(R.string.tools_spoofing_app_title)
            ToolDestination.PAYLOAD -> stringResource(R.string.tools_payload_title)
            ToolDestination.OVERLAY -> stringResource(R.string.tools_overlay_title)
            null -> null
        }

    val subScreenContent: (@Composable (PaddingValues) -> Unit)? =
        when (activeTool) {
            ToolDestination.INTEGRITY -> { padding ->
                IntegrityFixScreen(
                    viewModel = integrityViewModel,
                    onOpenTargetList = { activeTool = ToolDestination.INTEGRITY_TARGETS },
                    contentPadding = padding,
                )
            }
            ToolDestination.INTEGRITY_TARGETS -> { padding ->
                TargetListScreen(
                    viewModel = integrityViewModel,
                    contentPadding = padding,
                )
            }
            ToolDestination.SPOOF -> { padding ->
                FeaturesScreen(
                    viewModel = featuresViewModel,
                    onOpenPerAppSpoofing = { openSpoofApps(directly = false) },
                    contentPadding = padding,
                )
            }
            ToolDestination.SPOOF_APPS -> { padding ->
                SpoofingAppScreen(
                    viewModel = spoofingAppViewModel,
                    contentPadding = padding,
                )
            }
            ToolDestination.PAYLOAD -> { padding ->
                PayloadDumperScreen(
                    viewModel = payloadDumperViewModel,
                    contentPadding = padding,
                )
            }
            ToolDestination.OVERLAY -> { padding ->
                OverlaySettingsScreen(
                    viewModel = overlayViewModel,
                    contentPadding = padding,
                )
            }
            null -> null
        }

    EssentialsAppShell(
        tabs = tabs,
        pagerState = pagerState,
        subScreenTitle = subScreenTitle,
        subScreenIsBeta = false,
        onSubScreenBack =
            activeTool?.let { currentTool ->
                {
                    activeTool =
                        when (currentTool) {
                            ToolDestination.INTEGRITY_TARGETS -> ToolDestination.INTEGRITY
                            ToolDestination.SPOOF_APPS -> {
                                if (spoofAppsOpenedDirectly) {
                                    spoofAppsOpenedDirectly = false
                                    homeViewModel.refreshDiagnostics()
                                    null
                                } else {
                                    featuresViewModel.refresh(showFeedback = false)
                                    ToolDestination.SPOOF
                                }
                            }
                            ToolDestination.SPOOF -> {
                                homeViewModel.refreshDiagnostics()
                                null
                            }
                            else -> null
                        }
                }
            },
        subScreenContent = subScreenContent,
    )
}

private fun copySpecToClipboard(
    context: Context,
    label: String,
    value: String,
) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText(label, value))
    Toast.makeText(
        context,
        context.getString(R.string.copied_to_clipboard, label),
        Toast.LENGTH_SHORT,
    ).show()
}
