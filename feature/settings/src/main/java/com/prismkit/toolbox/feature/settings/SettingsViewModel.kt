package com.prismkit.toolbox.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.prismkit.toolbox.utils.AppHapticMode
import com.prismkit.toolbox.utils.HapticUtil
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class SettingsViewModel(
    private val repository: AppPreferencesRepository,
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
}

class SettingsViewModelFactory(
    private val repository: AppPreferencesRepository,
    private val initialPreferences: AppPreferences = AppPreferences(),
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(SettingsViewModel::class.java)) {
            return SettingsViewModel(repository, initialPreferences) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
    }
}
