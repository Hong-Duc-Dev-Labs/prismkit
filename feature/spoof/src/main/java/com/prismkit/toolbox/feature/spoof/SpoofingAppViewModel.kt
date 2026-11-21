package com.prismkit.toolbox.feature.spoof

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.prismkit.toolbox.backend.RemoteDataSyncService
import com.prismkit.toolbox.backend.SpoofBackend
import com.prismkit.toolbox.model.AppSpoofProfile
import com.prismkit.toolbox.model.AutoImportSummary
import com.prismkit.toolbox.model.BuiltInDevicePresets
import com.prismkit.toolbox.model.DevicePreset
import com.prismkit.toolbox.model.PerAppSpoofConfig
import com.prismkit.toolbox.model.SpoofBackendHealth
import com.prismkit.toolbox.model.SpoofValidation
import com.prismkit.toolbox.model.toDevicePreset
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class InstalledSpoofAppInfo(
    val packageName: String,
    val label: String,
    val isSystemApp: Boolean,
)

enum class SpoofingFeedback {
    REFRESHED,
    PROFILE_SAVED,
    PROFILE_REMOVED,
    PROFILE_TOGGLED,
    AUTO_IMPORT_DONE,
    AUTO_IMPORT_NO_CACHE,
    ERROR,
}

data class SpoofingAppUiState(
    val isLoading: Boolean = true,
    val isBusy: Boolean = false,
    val isLoadingApps: Boolean = false,
    val health: SpoofBackendHealth = SpoofBackendHealth(),
    val profiles: List<AppSpoofProfile> = emptyList(),
    val installedApps: List<InstalledSpoofAppInfo> = emptyList(),
    val remoteDevicePresets: List<DevicePreset> = emptyList(),
    val remoteAppPropsCount: Int = 0,
    val lastAutoImportSummary: AutoImportSummary? = null,
    val feedback: SpoofingFeedback? = null,
    val feedbackDetail: String? = null,
) {
    val allDevicePresets: List<DevicePreset>
        get() = (BuiltInDevicePresets.all + remoteDevicePresets).associateBy { it.id }.values.toList()
}

class SpoofingAppViewModel(
    private val appContext: Context? = null,
    private val backend: SpoofBackend,
    private val remoteSyncService: RemoteDataSyncService,
    private val installedAppsLoader: suspend () -> List<InstalledSpoofAppInfo> = {
        loadInstalledPackages(appContext)
    },
) : ViewModel() {
    private val _uiState = MutableStateFlow(SpoofingAppUiState())
    val uiState: StateFlow<SpoofingAppUiState> = _uiState.asStateFlow()

    private val backendMutex = Mutex()
    private val appsMutex = Mutex()
    private var appsLoaded = false

    init {
        refresh(showFeedback = false)
    }

    fun refresh(showFeedback: Boolean = false) {
        viewModelScope.launch {
            backendMutex.withLock {
                _uiState.update { it.copy(isLoading = true) }
                try {
                    val health = backend.probeHealth()
                    val config = backend.readPerAppProfiles().getOrThrow()
                    val devicePresets = remoteSyncService.readCachedDevicePresets().map { it.toDevicePreset() }
                    val appPropsCount = remoteSyncService.readCachedAppPropPresets().size
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            health = health,
                            profiles = config.profiles,
                            remoteDevicePresets = devicePresets,
                            remoteAppPropsCount = appPropsCount,
                            feedback = if (showFeedback) SpoofingFeedback.REFRESHED else it.feedback,
                            feedbackDetail = if (showFeedback) null else it.feedbackDetail,
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    _uiState.update { it.copy(isLoading = false) }
                    emitError(t)
                }
            }
        }
    }

    fun loadInstalledAppsIfNeeded(force: Boolean = false) {
        viewModelScope.launch {
            ensureInstalledAppsLoaded(force = force)
        }
    }

    private suspend fun ensureInstalledAppsLoaded(force: Boolean = false): List<InstalledSpoofAppInfo> =
        appsMutex.withLock {
            if (appsLoaded && !force) {
                return@withLock _uiState.value.installedApps
            }
            _uiState.update { it.copy(isLoadingApps = true) }
            try {
                val loaded = withContext(Dispatchers.IO) { installedAppsLoader() }
                appsLoaded = true
                _uiState.update { it.copy(installedApps = loaded, isLoadingApps = false) }
                loaded
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                _uiState.update { it.copy(isLoadingApps = false) }
                emitError(t)
                _uiState.value.installedApps
            }
        }

    fun saveProfile(profile: AppSpoofProfile) {
        launchBusyBackendAction {
            val pkg = profile.packageName.trim()
            require(SpoofValidation.isValidPackageName(pkg)) {
                "Invalid Android package name: '${profile.packageName}'"
            }
            val validatedProps = SpoofPropKeyValidator.validatePropsMap(profile.props).getOrThrow()
            val cleaned =
                profile.copy(
                    packageName = pkg,
                    presetName = profile.presetName.trim(),
                    props = validatedProps,
                )
            val nextList = _uiState.value.profiles.filterNot { it.packageName == pkg } + cleaned
            persistProfiles(nextList, feedback = SpoofingFeedback.PROFILE_SAVED)
        }
    }

    fun setProfileEnabled(
        packageName: String,
        enabled: Boolean,
    ) {
        launchBusyBackendAction {
            val current = _uiState.value.profiles
            if (current.none { it.packageName == packageName }) return@launchBusyBackendAction
            val nextList =
                current.map {
                    if (it.packageName == packageName) it.copy(enabled = enabled) else it
                }
            persistProfiles(nextList, feedback = SpoofingFeedback.PROFILE_TOGGLED)
        }
    }

    fun removeProfile(packageName: String) {
        launchBusyBackendAction {
            val nextList = _uiState.value.profiles.filterNot { it.packageName == packageName }
            persistProfiles(nextList, feedback = SpoofingFeedback.PROFILE_REMOVED)
        }
    }

    fun autoImportFromRemoteCache() {
        launchBusyBackendAction {
            val remotePresets = remoteSyncService.readCachedAppPropPresets()
            if (remotePresets.isEmpty()) {
                _uiState.update {
                    it.copy(
                        remoteAppPropsCount = 0,
                        feedback = SpoofingFeedback.AUTO_IMPORT_NO_CACHE,
                        feedbackDetail = null,
                    )
                }
                return@launchBusyBackendAction
            }
            val installed = ensureInstalledAppsLoaded(force = false).map { it.packageName }.toSet()
            val (updatedProfiles, summary) =
                AppPropsAutoImporter.mergeAutoImport(
                    existingProfiles = _uiState.value.profiles,
                    installedPackages = installed,
                    remotePresets = remotePresets,
                )
            persistProfiles(
                profiles = updatedProfiles,
                feedback = SpoofingFeedback.AUTO_IMPORT_DONE,
                remoteAppPropsCount = remotePresets.size,
                autoImportSummary = summary,
            )
        }
    }

    private fun launchBusyBackendAction(action: suspend () -> Unit) {
        viewModelScope.launch {
            backendMutex.withLock {
                _uiState.update { it.copy(isBusy = true) }
                try {
                    action()
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    emitError(t)
                } finally {
                    _uiState.update { it.copy(isBusy = false) }
                }
            }
        }
    }

    fun consumeFeedback() {
        _uiState.update { it.copy(feedback = null, feedbackDetail = null) }
    }

    private suspend fun persistProfiles(
        profiles: List<AppSpoofProfile>,
        feedback: SpoofingFeedback,
        remoteAppPropsCount: Int? = null,
        autoImportSummary: AutoImportSummary? = null,
    ) {
        backend.writePerAppProfiles(PerAppSpoofConfig(profiles = profiles)).getOrThrow()
        val readBack = backend.readPerAppProfiles().getOrThrow()
        val health = backend.probeHealth()
        _uiState.update {
            it.copy(
                health = health,
                profiles = readBack.profiles,
                remoteAppPropsCount = remoteAppPropsCount ?: it.remoteAppPropsCount,
                lastAutoImportSummary = autoImportSummary ?: it.lastAutoImportSummary,
                feedback = feedback,
                feedbackDetail = null,
            )
        }
    }

    private fun emitError(t: Throwable) {
        _uiState.update {
            it.copy(
                feedback = SpoofingFeedback.ERROR,
                feedbackDetail = t.message?.ifBlank { "Unexpected error" } ?: "Unexpected error",
            )
        }
    }

    companion object {
        private fun loadInstalledPackages(context: Context?): List<InstalledSpoofAppInfo> {
            val pm = context?.packageManager ?: return emptyList()
            val apps =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0L))
                } else {
                    @Suppress("DEPRECATION")
                    pm.getInstalledApplications(0)
                }
            return apps
                .map { info ->
                    val label = runCatching { pm.getApplicationLabel(info).toString() }.getOrDefault(info.packageName)
                    val isSystem =
                        (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0 ||
                            (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
                    InstalledSpoofAppInfo(
                        packageName = info.packageName,
                        label = label.ifBlank { info.packageName },
                        isSystemApp = isSystem,
                    )
                }.sortedBy { it.label.lowercase(Locale.ROOT) }
        }
    }
}

class SpoofingAppViewModelFactory(
    private val appContext: Context,
    private val backend: SpoofBackend,
    private val remoteSyncService: RemoteDataSyncService,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(SpoofingAppViewModel::class.java)) {
            return SpoofingAppViewModel(
                appContext = appContext.applicationContext,
                backend = backend,
                remoteSyncService = remoteSyncService,
            ) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
    }
}
