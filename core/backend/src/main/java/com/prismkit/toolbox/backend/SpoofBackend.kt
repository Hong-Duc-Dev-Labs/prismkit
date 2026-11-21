package com.prismkit.toolbox.backend

import com.prismkit.toolbox.model.FeatureFlags
import com.prismkit.toolbox.model.PerAppSpoofConfig
import com.prismkit.toolbox.model.SpoofBackendHealth
import com.prismkit.toolbox.model.SystemTweakCommand
import com.prismkit.toolbox.model.SystemTweaksState

/**
 * Stable backend boundary for Xposed / feature flags, per-app spoofing profiles,
 * and system tweaks (Variant 1 YukiHook `MODE_WORLD_READABLE` SharedPreferences + PrivilegeProvider,
 * and future Variant 2 `Settings.Secure` / framework DEX adapter).
 */
interface SpoofBackend {
    suspend fun probeHealth(): SpoofBackendHealth

    suspend fun isHookActive(): Boolean

    suspend fun readFeatureFlags(): Result<FeatureFlags>

    suspend fun writeFeatureFlags(flags: FeatureFlags): Result<Unit>

    suspend fun readPerAppProfiles(): Result<PerAppSpoofConfig>

    suspend fun writePerAppProfiles(config: PerAppSpoofConfig): Result<Unit>

    suspend fun readSystemTweaksState(): Result<SystemTweaksState>

    suspend fun applySystemTweak(command: SystemTweakCommand): Result<Unit>

    suspend fun resetAll(clearPerAppProfiles: Boolean = false): Result<Unit>
}
