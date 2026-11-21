package com.prismkit.toolbox.feature.spoof

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.prismkit.toolbox.backend.SpoofBackend
import com.prismkit.toolbox.model.FeatureFlags
import com.prismkit.toolbox.model.SpoofBackendHealth
import com.prismkit.toolbox.model.SystemTweakCommand
import com.prismkit.toolbox.model.SystemTweaksState
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class SpoofFeedback {
    REFRESHED,
    FLAGS_SAVED,
    TWEAK_APPLIED,
    SETPROP_APPLIED,
    RESET_DONE,
    ERROR,
}

data class FeaturesUiState(
    val isLoading: Boolean = true,
    val isBusy: Boolean = false,
    val health: SpoofBackendHealth = SpoofBackendHealth(),
    val flags: FeatureFlags = FeatureFlags(),
    val tweaksState: SystemTweaksState = SystemTweaksState(),
    val configuredAppsCount: Int = 0,
    val enabledAppsCount: Int = 0,
    val feedback: SpoofFeedback? = null,
    val feedbackDetail: String? = null,
)

class FeaturesViewModel(
    private val backend: SpoofBackend,
) : ViewModel() {
    private val _uiState = MutableStateFlow(FeaturesUiState())
    val uiState: StateFlow<FeaturesUiState> = _uiState.asStateFlow()

    private val backendMutex = Mutex()

    init {
        refresh(showFeedback = false)
    }

    fun refresh(showFeedback: Boolean = false) {
        viewModelScope.launch {
            backendMutex.withLock {
                _uiState.update { it.copy(isLoading = true) }
                try {
                    loadSnapshot(
                        tweaksOverride = backend.readSystemTweaksState().getOrDefault(SystemTweaksState()),
                        feedback = if (showFeedback) SpoofFeedback.REFRESHED else null,
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    emitError(t)
                } finally {
                    _uiState.update { it.copy(isLoading = false) }
                }
            }
        }
    }

    fun updateFlags(transform: (FeatureFlags) -> FeatureFlags) {
        launchBusyBackendAction {
            val nextFlags = transform(_uiState.value.flags)
            backend.writeFeatureFlags(nextFlags).getOrThrow()
            val health = backend.probeHealth()
            _uiState.update {
                it.copy(
                    health = health,
                    flags = nextFlags,
                    feedback = SpoofFeedback.FLAGS_SAVED,
                    feedbackDetail = null,
                )
            }
        }
    }

    fun setRotationSuggestions(enabled: Boolean) {
        applyTweak(
            command = SystemTweakCommand.SetRotationSuggestions(enabled),
            onSuccessState = { state -> state.copy(showRotationSuggestions = enabled) },
        )
    }

    fun setShowTouches(enabled: Boolean) {
        applyTweak(
            command = SystemTweakCommand.SetShowTouches(enabled),
            onSuccessState = { state -> state.copy(showTouches = enabled) },
        )
    }

    private fun applyTweak(
        command: SystemTweakCommand,
        onSuccessState: (SystemTweaksState) -> SystemTweaksState,
    ) {
        launchBusyBackendAction {
            backend.applySystemTweak(command).getOrThrow()
            val refreshed = backend.readSystemTweaksState().getOrDefault(onSuccessState(_uiState.value.tweaksState))
            _uiState.update {
                it.copy(
                    tweaksState = refreshed,
                    feedback = SpoofFeedback.TWEAK_APPLIED,
                    feedbackDetail = null,
                )
            }
        }
    }

    fun applySystemProp(
        key: String,
        value: String,
    ) {
        launchBusyBackendAction {
            val trimmed = key.trim()
            backend.applySystemTweak(SystemTweakCommand.SetSystemProp(trimmed, value)).getOrThrow()
            _uiState.update {
                it.copy(
                    feedback = SpoofFeedback.SETPROP_APPLIED,
                    feedbackDetail = trimmed,
                )
            }
        }
    }

    fun resetDefaults(clearPerAppProfiles: Boolean) {
        launchBusyBackendAction {
            backend.resetAll(clearPerAppProfiles).getOrThrow()
            loadSnapshot(feedback = SpoofFeedback.RESET_DONE)
        }
    }

    private suspend fun loadSnapshot(
        tweaksOverride: SystemTweaksState? = null,
        feedback: SpoofFeedback? = null,
    ) {
        val health = backend.probeHealth()
        val flags = backend.readFeatureFlags().getOrThrow()
        val perApp = backend.readPerAppProfiles().getOrThrow()
        _uiState.update {
            it.copy(
                health = health,
                flags = flags,
                tweaksState = tweaksOverride ?: it.tweaksState,
                configuredAppsCount = perApp.profiles.size,
                enabledAppsCount = perApp.profiles.count { profile -> profile.enabled },
                feedback = feedback ?: it.feedback,
                feedbackDetail = if (feedback != null && feedback != SpoofFeedback.ERROR) null else it.feedbackDetail,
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

    private fun emitError(t: Throwable) {
        _uiState.update {
            it.copy(
                feedback = SpoofFeedback.ERROR,
                feedbackDetail = t.message?.ifBlank { "Unexpected error" } ?: "Unexpected error",
            )
        }
    }
}

class FeaturesViewModelFactory(
    private val backend: SpoofBackend,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(FeaturesViewModel::class.java)) {
            return FeaturesViewModel(backend = backend) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
    }
}
