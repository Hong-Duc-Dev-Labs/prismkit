package com.prismkit.toolbox.feature.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import com.prismkit.toolbox.model.PrivilegePreference
import com.prismkit.toolbox.utils.AppHapticMode
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import okio.Path.Companion.toOkioPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AppPreferencesRepositoryTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun defaultPreferencesMatchDesignContract() =
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val file = File(tempFolder.root, "defaults.preferences_pb")
            val dataStore = PreferenceDataStoreFactory.createWithPath(scope = scope) { file.toOkioPath() }
            val repo = AppPreferencesRepository(dataStore)

            val prefs = repo.preferencesFlow.first()

            assertEquals(ThemeMode.SYSTEM, prefs.themeMode)
            assertTrue(prefs.pitchBlackTheme)
            assertTrue(prefs.dynamicColor)
            assertEquals(AppPreferences.DEFAULT_ACCENT_SEED, prefs.accentSeed)
            assertTrue(prefs.hapticsEnabled)
            assertEquals(AppHapticMode.ENABLED, prefs.hapticMode)
            assertEquals("", prefs.languageTag)
            assertEquals(PrivilegePreference.AUTO, prefs.privilegePreference)
            assertFalse(prefs.rootFallbackEnabled)

            scope.coroutineContext.job.cancelAndJoin()
        }

    @Test
    fun updatesPersistAcrossRepositoryReinstantiation() =
        runBlocking {
            val file = File(tempFolder.root, "persisted.preferences_pb")
            val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val ds1 = PreferenceDataStoreFactory.createWithPath(scope = scope1) { file.toOkioPath() }
            val repo1 = AppPreferencesRepository(ds1)

            repo1.updatePreferences(
                themeMode = ThemeMode.DARK,
                pitchBlackTheme = false,
                dynamicColor = false,
                accentSeed = 0xFF1A73E8.toInt(),
                hapticsEnabled = false,
                hapticMode = AppHapticMode.STRONGER,
                languageTag = "vi",
                privilegePreference = PrivilegePreference.SHIZUKU,
                rootFallbackEnabled = true,
            )
            scope1.coroutineContext.job.cancelAndJoin()

            val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val ds2 = PreferenceDataStoreFactory.createWithPath(scope = scope2) { file.toOkioPath() }
            val repo2 = AppPreferencesRepository(ds2)

            val reloaded = repo2.preferencesFlow.first()
            assertEquals(ThemeMode.DARK, reloaded.themeMode)
            assertFalse(reloaded.pitchBlackTheme)
            assertFalse(reloaded.dynamicColor)
            assertEquals(0xFF1A73E8.toInt(), reloaded.accentSeed)
            assertFalse(reloaded.hapticsEnabled)
            assertEquals(AppHapticMode.STRONGER, reloaded.hapticMode)
            assertEquals("vi", reloaded.languageTag)
            assertEquals(PrivilegePreference.SHIZUKU, reloaded.privilegePreference)
            assertTrue(reloaded.rootFallbackEnabled)

            scope2.coroutineContext.job.cancelAndJoin()
        }

    @Test
    fun individualSetterUpdatesThemeMode() =
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val file = File(tempFolder.root, "theme_setter.preferences_pb")
            val dataStore = PreferenceDataStoreFactory.createWithPath(scope = scope) { file.toOkioPath() }
            val repo = AppPreferencesRepository(dataStore)

            repo.setThemeMode(ThemeMode.LIGHT)
            val prefs = repo.preferencesFlow.first()
            assertEquals(ThemeMode.LIGHT, prefs.themeMode)

            scope.coroutineContext.job.cancelAndJoin()
        }

    @Test
    fun corruptEnumStringsFallbackSafely() =
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val file = File(tempFolder.root, "corrupt.preferences_pb")
            val dataStore = PreferenceDataStoreFactory.createWithPath(scope = scope) { file.toOkioPath() }
            dataStore.edit { prefs ->
                prefs[AppPreferencesRepository.KEY_THEME_MODE] = "INVALID_MODE"
                prefs[AppPreferencesRepository.KEY_HAPTIC_MODE] = "DISABLED"
                prefs[AppPreferencesRepository.KEY_PRIVILEGE_PREFERENCE] = "BOGUS_PREF"
            }

            val repo = AppPreferencesRepository(dataStore)
            val prefs = repo.preferencesFlow.first()

            assertEquals(ThemeMode.SYSTEM, prefs.themeMode)
            assertEquals(AppHapticMode.ENABLED, prefs.hapticMode)
            assertEquals(PrivilegePreference.AUTO, prefs.privilegePreference)

            scope.coroutineContext.job.cancelAndJoin()
        }

    @Test
    fun partialUpdatePreservesOtherDefaults() =
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val file = File(tempFolder.root, "partial_update.preferences_pb")
            val dataStore = PreferenceDataStoreFactory.createWithPath(scope = scope) { file.toOkioPath() }
            val repo = AppPreferencesRepository(dataStore)

            repo.updatePreferences(
                accentSeed = 0xFF1E8E3E.toInt(),
                dynamicColor = false,
            )

            val prefs = repo.preferencesFlow.first()
            assertEquals(0xFF1E8E3E.toInt(), prefs.accentSeed)
            assertFalse(prefs.dynamicColor)
            assertTrue(prefs.pitchBlackTheme)
            assertEquals(ThemeMode.SYSTEM, prefs.themeMode)
            assertTrue(prefs.hapticsEnabled)
            assertEquals(AppHapticMode.ENABLED, prefs.hapticMode)

            scope.coroutineContext.job.cancelAndJoin()
        }

    @Test
    fun latestPreferencesUpdatesSynchronouslyWithoutCollectingFlow() =
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val file = File(tempFolder.root, "latest_sync.preferences_pb")
            val dataStore = PreferenceDataStoreFactory.createWithPath(scope = scope) { file.toOkioPath() }
            val repo = AppPreferencesRepository(dataStore)

            repo.setPrivilegePreference(PrivilegePreference.ROOT)

            assertEquals(PrivilegePreference.ROOT, repo.latestPreferences.privilegePreference)
            assertTrue(repo.latestPreferences.pitchBlackTheme)

            scope.coroutineContext.job.cancelAndJoin()
        }
}
