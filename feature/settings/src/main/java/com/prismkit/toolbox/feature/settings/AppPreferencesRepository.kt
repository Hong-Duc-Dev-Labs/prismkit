package com.prismkit.toolbox.feature.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.prismkit.toolbox.model.PrivilegePreference
import com.prismkit.toolbox.utils.AppHapticMode
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach

enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK,
}

data class AppPreferences(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val pitchBlackTheme: Boolean = true,
    val dynamicColor: Boolean = true,
    val accentSeed: Int = DEFAULT_ACCENT_SEED,
    val hapticsEnabled: Boolean = true,
    val hapticMode: AppHapticMode = AppHapticMode.ENABLED,
    val languageTag: String = "",
    val privilegePreference: PrivilegePreference = PrivilegePreference.AUTO,
    val rootFallbackEnabled: Boolean = false,
) {
    companion object {
        const val DEFAULT_ACCENT_SEED: Int = 0xFF6750A4.toInt()
        val ACCENT_PALETTE: List<Int> =
            listOf(
                0xFF6750A4.toInt(), // Expressive Violet
                0xFF1A73E8.toInt(), // Cobalt Blue
                0xFF1E8E3E.toInt(), // Emerald Green
                0xFFE37400.toInt(), // Amber Orange
                0xFFD93025.toInt(), // Crimson Rose
                0xFF00897B.toInt(), // Deep Teal
            )
    }
}

private val Context.prismKitPreferencesDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "prismkit_settings",
)

/**
 * DataStore-backed persistence for appearance, privilege, haptic feedback and locale preferences.
 */
class AppPreferencesRepository(
    private val dataStore: DataStore<Preferences>,
) {
    @Volatile
    var latestPreferences: AppPreferences = AppPreferences()
        private set

    val preferencesFlow: Flow<AppPreferences> =
        dataStore.data
            .catch { exception ->
                if (exception is IOException) {
                    emit(emptyPreferences())
                } else {
                    throw exception
                }
            }.map(::mapPreferences)
            .onEach { latestPreferences = it }

    suspend fun setThemeMode(mode: ThemeMode) {
        editAndSync { it[KEY_THEME_MODE] = mode.name }
    }

    suspend fun setPitchBlackTheme(enabled: Boolean) {
        editAndSync { it[KEY_PITCH_BLACK] = enabled }
    }

    suspend fun setDynamicColor(enabled: Boolean) {
        editAndSync { it[KEY_DYNAMIC_COLOR] = enabled }
    }

    suspend fun setAccentSeed(seedArgb: Int) {
        editAndSync { it[KEY_ACCENT_SEED] = seedArgb }
    }

    suspend fun setHapticsEnabled(enabled: Boolean) {
        editAndSync { it[KEY_HAPTICS_ENABLED] = enabled }
    }

    suspend fun setHapticMode(mode: AppHapticMode) {
        editAndSync { it[KEY_HAPTIC_MODE] = mode.name }
    }

    suspend fun setLanguageTag(tag: String) {
        editAndSync { it[KEY_LANGUAGE_TAG] = tag }
    }

    suspend fun setPrivilegePreference(preference: PrivilegePreference) {
        editAndSync { it[KEY_PRIVILEGE_PREFERENCE] = preference.name }
    }

    suspend fun setRootFallbackEnabled(enabled: Boolean) {
        editAndSync { it[KEY_ROOT_FALLBACK_ENABLED] = enabled }
    }

    suspend fun updatePreferences(
        themeMode: ThemeMode? = null,
        pitchBlackTheme: Boolean? = null,
        dynamicColor: Boolean? = null,
        accentSeed: Int? = null,
        hapticsEnabled: Boolean? = null,
        hapticMode: AppHapticMode? = null,
        languageTag: String? = null,
        privilegePreference: PrivilegePreference? = null,
        rootFallbackEnabled: Boolean? = null,
    ) {
        editAndSync { prefs ->
            themeMode?.let { prefs[KEY_THEME_MODE] = it.name }
            pitchBlackTheme?.let { prefs[KEY_PITCH_BLACK] = it }
            dynamicColor?.let { prefs[KEY_DYNAMIC_COLOR] = it }
            accentSeed?.let { prefs[KEY_ACCENT_SEED] = it }
            hapticsEnabled?.let { prefs[KEY_HAPTICS_ENABLED] = it }
            hapticMode?.let { prefs[KEY_HAPTIC_MODE] = it.name }
            languageTag?.let { prefs[KEY_LANGUAGE_TAG] = it }
            privilegePreference?.let { prefs[KEY_PRIVILEGE_PREFERENCE] = it.name }
            rootFallbackEnabled?.let { prefs[KEY_ROOT_FALLBACK_ENABLED] = it }
        }
    }

    private suspend fun editAndSync(
        transform: (androidx.datastore.preferences.core.MutablePreferences) -> Unit,
    ) {
        val updated = dataStore.edit(transform)
        latestPreferences = mapPreferences(updated)
    }

    private fun mapPreferences(prefs: Preferences): AppPreferences =
        AppPreferences(
            themeMode = parseEnum(prefs[KEY_THEME_MODE], ThemeMode.SYSTEM),
            pitchBlackTheme = prefs[KEY_PITCH_BLACK] ?: true,
            dynamicColor = prefs[KEY_DYNAMIC_COLOR] ?: true,
            accentSeed = prefs[KEY_ACCENT_SEED] ?: AppPreferences.DEFAULT_ACCENT_SEED,
            hapticsEnabled = prefs[KEY_HAPTICS_ENABLED] ?: true,
            hapticMode = parseHapticMode(prefs[KEY_HAPTIC_MODE]),
            languageTag = prefs[KEY_LANGUAGE_TAG] ?: "",
            privilegePreference = parseEnum(prefs[KEY_PRIVILEGE_PREFERENCE], PrivilegePreference.AUTO),
            rootFallbackEnabled = prefs[KEY_ROOT_FALLBACK_ENABLED] ?: false,
        )

    private inline fun <reified T : Enum<T>> parseEnum(
        raw: String?,
        default: T,
    ): T {
        if (raw.isNullOrBlank()) return default
        return runCatching { enumValueOf<T>(raw) }.getOrDefault(default)
    }

    private fun parseHapticMode(raw: String?): AppHapticMode {
        val parsed = parseEnum(raw, AppHapticMode.ENABLED)
        return if (parsed == AppHapticMode.DISABLED) AppHapticMode.ENABLED else parsed
    }

    companion object {
        internal val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
        internal val KEY_PITCH_BLACK = booleanPreferencesKey("pitch_black_theme")
        internal val KEY_DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        internal val KEY_ACCENT_SEED = intPreferencesKey("accent_seed")
        internal val KEY_HAPTICS_ENABLED = booleanPreferencesKey("haptics_enabled")
        internal val KEY_HAPTIC_MODE = stringPreferencesKey("haptic_mode")
        internal val KEY_LANGUAGE_TAG = stringPreferencesKey("language_tag")
        internal val KEY_PRIVILEGE_PREFERENCE = stringPreferencesKey("privilege_preference")
        internal val KEY_ROOT_FALLBACK_ENABLED = booleanPreferencesKey("root_fallback_enabled")

        fun create(context: Context): AppPreferencesRepository =
            AppPreferencesRepository(context.applicationContext.prismKitPreferencesDataStore)
    }
}
