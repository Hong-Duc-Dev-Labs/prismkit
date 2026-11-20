package com.prismkit.toolbox.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.prismkit.toolbox.model.PrivilegePreference
import com.prismkit.toolbox.model.PrivilegeStatus
import com.prismkit.toolbox.privilege.PrivilegeManager
import com.prismkit.toolbox.utils.AppHapticMode
import com.prismkit.toolbox.utils.HapticUtil
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class SettingsFeedback {
    FALLBACK_GRANTED,
    ROOT_REQUIRED_FALLBACK,
    ROOT_GRANTED,
    ROOT_DENIED,
    SHIZUKU_NOT_INSTALLED,
    SHIZUKU_NOT_RUNNING,
    SHIZUKU_STATUS_UPDATED,
    WRITE_SETTINGS_GRANTED,
    OVERLAY_GRANTED,
    ACTION_FAILED,
}

class SettingsViewModel(
    private val repository: AppPreferencesRepository,
    private val privilegeManager: PrivilegeManager,
    initialPreferences: AppPreferences = AppPreferences(),
) : ViewModel() {
    val preferences: StateFlow<AppPreferences> =
        repository.preferencesFlow
            .onEach { prefs ->
                HapticUtil.isAppHapticsEnabled.value = prefs.hapticsEnabled
                HapticUtil.hapticMode.value = prefs.hapticMode
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.Eagerly,
                initialValue = initialPreferences,
            )

    val privilegeStatus: StateFlow<PrivilegeStatus> = privilegeManager.status

    private val _feedbackMessage = MutableStateFlow<SettingsFeedback?>(null)
    val feedbackMessage: StateFlow<SettingsFeedback?> = _feedbackMessage.asStateFlow()

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { repository.setThemeMode(mode) }
    }

    fun setPitchBlackTheme(enabled: Boolean) {
        viewModelScope.launch { repository.setPitchBlackTheme(enabled) }
    }

    fun setDynamicColor(enabled: Boolean) {
        viewModelScope.launch { repository.setDynamicColor(enabled) }
    }

    fun selectAccentSeed(seedArgb: Int) {
        viewModelScope.launch {
            repository.updatePreferences(
                accentSeed = seedArgb,
                dynamicColor = false,
            )
        }
    }

    fun setHapticsEnabled(enabled: Boolean) {
        HapticUtil.isAppHapticsEnabled.value = enabled
        viewModelScope.launch { repository.setHapticsEnabled(enabled) }
    }

    fun setHapticMode(mode: AppHapticMode) {
        HapticUtil.hapticMode.value = mode
        viewModelScope.launch { repository.setHapticMode(mode) }
    }

    fun setLanguageTag(tag: String) {
        viewModelScope.launch { repository.setLanguageTag(tag) }
    }

    fun refreshPrivileges() {
        viewModelScope.launch {
            privilegeManager.refreshStatus()
        }
    }

    fun setPrivilegePreference(preference: PrivilegePreference) {
        viewModelScope.launch {
            repository.setPrivilegePreference(preference)
            privilegeManager.refreshStatus()
        }
    }

    fun setRootFallbackEnabled(enabled: Boolean) {
        viewModelScope.launch {
            repository.setRootFallbackEnabled(enabled)
            val status = privilegeManager.refreshStatus()
            if (!enabled) return@launch
            if (!status.rootGranted) {
                _feedbackMessage.value = SettingsFeedback.ROOT_REQUIRED_FALLBACK
                return@launch
            }
            val result = privilegeManager.enableRootFallbackPermissions()
            _feedbackMessage.value =
                if (result.isSuccess) SettingsFeedback.FALLBACK_GRANTED else SettingsFeedback.ACTION_FAILED
        }
    }

    fun requestRootAccess() {
        viewModelScope.launch {
            val status = privilegeManager.requestRootAccess()
            _feedbackMessage.value =
                if (status.rootGranted) SettingsFeedback.ROOT_GRANTED else SettingsFeedback.ROOT_DENIED
        }
    }

    fun requestShizukuPermission() {
        if (privilegeManager.requestShizukuPermission()) return
        viewModelScope.launch {
            val status = privilegeManager.refreshStatus()
            _feedbackMessage.value =
                when {
                    !status.shizukuInstalled -> SettingsFeedback.SHIZUKU_NOT_INSTALLED
                    !status.shizukuRunning -> SettingsFeedback.SHIZUKU_NOT_RUNNING
                    else -> SettingsFeedback.SHIZUKU_STATUS_UPDATED
                }
        }
    }

    fun grantWriteSettingsViaRoot() {
        viewModelScope.launch {
            val result = privilegeManager.enableRootFallbackPermissions()
            _feedbackMessage.value =
                if (result.isSuccess) SettingsFeedback.WRITE_SETTINGS_GRANTED else SettingsFeedback.ACTION_FAILED
        }
    }

    fun grantOverlayViaPrivileged() {
        viewModelScope.launch {
            val result = privilegeManager.grantAppPermission("android.permission.SYSTEM_ALERT_WINDOW")
            _feedbackMessage.value =
                if (result.isSuccess) SettingsFeedback.OVERLAY_GRANTED else SettingsFeedback.ACTION_FAILED
        }
    }

    fun consumeFeedbackMessage() {
        _feedbackMessage.value = null
    }
}

class SettingsViewModelFactory(
    private val repository: AppPreferencesRepository,
    private val privilegeManager: PrivilegeManager,
    private val initialPreferences: AppPreferences = AppPreferences(),
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(SettingsViewModel::class.java)) {
            return SettingsViewModel(
                repository = repository,
                privilegeManager = privilegeManager,
                initialPreferences = initialPreferences,
            ) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
    }
}
