package com.prismkit.toolbox.backend

import android.content.Context
import android.content.SharedPreferences
import com.prismkit.toolbox.model.AppSpoofProfile
import com.prismkit.toolbox.model.FeatureFlags
import com.prismkit.toolbox.model.PerAppSpoofConfig
import com.prismkit.toolbox.model.PrivilegeMode
import com.prismkit.toolbox.model.PrivilegeStatus
import com.prismkit.toolbox.model.ShellResult
import com.prismkit.toolbox.model.SpoofBackendHealth
import com.prismkit.toolbox.model.SpoofBackendKind
import com.prismkit.toolbox.model.SpoofPrefsContract
import com.prismkit.toolbox.model.SpoofStorageMode
import com.prismkit.toolbox.model.SpoofValidation
import com.prismkit.toolbox.model.SystemTweakCommand
import com.prismkit.toolbox.model.SystemTweaksState
import com.prismkit.toolbox.privilege.PrivilegeProvider
import java.io.FileNotFoundException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpoofBackendContractTest {
    private class InMemorySpoofPrefsStore(
        var allowWorldReadable: Boolean = true,
    ) : SpoofPrefsStore {
        val worldData = linkedMapOf<String, String>()
        val draftData = linkedMapOf<String, String>()

        override fun storageMode(): SpoofStorageMode =
            if (allowWorldReadable) SpoofStorageMode.WORLD_READABLE else SpoofStorageMode.PRIVATE_FALLBACK

        override fun isWorldReadableReady(): Boolean = allowWorldReadable

        override fun readString(
            key: String,
            defaultValue: String,
        ): String = (if (allowWorldReadable) worldData[key] else draftData[key]) ?: defaultValue

        override fun writeEntries(entries: Map<String, String>): Result<SpoofStorageMode> {
            val target = if (allowWorldReadable) worldData else draftData
            target.putAll(entries)
            return Result.success(storageMode())
        }
    }

    private class FakePrivilegeProvider(
        var privilegeMode: PrivilegeMode = PrivilegeMode.ROOT,
        var resetpropPath: String? = null,
    ) : PrivilegeProvider {
        val executed = mutableListOf<List<String>>()
        val settingsState = linkedMapOf<String, String>()

        override val mode: PrivilegeMode
            get() = privilegeMode

        override suspend fun detectStatus(): PrivilegeStatus =
            PrivilegeStatus(
                activeMode = privilegeMode,
                rootGranted = privilegeMode == PrivilegeMode.ROOT,
                shizukuAuthorized = privilegeMode == PrivilegeMode.SHIZUKU,
            )

        override suspend fun exec(vararg argv: String): ShellResult {
            val args = argv.toList()
            executed += args
            if (args == listOf("which", "resetprop")) {
                val path = resetpropPath
                return if (path != null) {
                    ShellResult(exitCode = 0, stdout = listOf(path))
                } else {
                    ShellResult(exitCode = 1)
                }
            }
            if (args.size == 3 && args[0] == "test" && args[1] == "-x") {
                return if (args[2] == resetpropPath) ShellResult(exitCode = 0) else ShellResult(exitCode = 1)
            }
            if (args.size == 5 && args[0] == "settings" && args[1] == "put") {
                settingsState["${args[2]}/${args[3]}"] = args[4]
                return ShellResult(exitCode = 0)
            }
            if (args.size == 4 && args[0] == "settings" && args[1] == "get") {
                val value = settingsState["${args[2]}/${args[3]}"] ?: "null"
                return ShellResult(exitCode = 0, stdout = listOf(value))
            }
            return ShellResult(exitCode = 0)
        }

        override suspend fun readFile(path: String): Result<ByteArray> = Result.failure(FileNotFoundException(path))

        override suspend fun writeFileAtomic(
            path: String,
            bytes: ByteArray,
            modeOctal: String,
        ): Result<Unit> = Result.success(Unit)

        override suspend fun grantAppPermission(permission: String): Result<Unit> = Result.success(Unit)
    }

    /**
     * Simulates future Variant 2 (`Settings.Secure` + Framework Hook DEX) against the identical [SpoofBackend] contract.
     */
    private class FakeSettingsSecureSpoofBackend(
        private val privilegeProvider: FakePrivilegeProvider,
    ) : SpoofBackend {
        private val secureMap = linkedMapOf<String, String>()
        private val executor = SystemTweaksExecutor(privilegeProvider)
        private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

        override suspend fun probeHealth(): SpoofBackendHealth {
            val status = privilegeProvider.detectStatus()
            val tweaksOk = status.activeMode == PrivilegeMode.ROOT || status.activeMode == PrivilegeMode.SHIZUKU
            return SpoofBackendHealth(
                backendKind = SpoofBackendKind.SETTINGS_SECURE,
                hookActive = true,
                storageMode = SpoofStorageMode.SETTINGS_SECURE,
                writable = true,
                worldReadableReady = true,
                systemTweaksSupported = tweaksOk,
                setpropSupported = status.activeMode == PrivilegeMode.ROOT && status.rootGranted,
                diagnosticsMessage = "Settings.Secure Framework Hook simulation",
            )
        }

        override suspend fun isHookActive(): Boolean = true

        override suspend fun readFeatureFlags(): Result<FeatureFlags> {
            val raw = secureMap[SpoofPrefsContract.KEY_FEATURE_FLAGS_JSON] ?: return Result.success(FeatureFlags())
            return runCatching { json.decodeFromString(FeatureFlags.serializer(), raw) }
        }

        override suspend fun writeFeatureFlags(flags: FeatureFlags): Result<Unit> {
            secureMap[SpoofPrefsContract.KEY_FEATURE_FLAGS_JSON] = json.encodeToString(FeatureFlags.serializer(), flags)
            return Result.success(Unit)
        }

        override suspend fun readPerAppProfiles(): Result<PerAppSpoofConfig> {
            val raw = secureMap[SpoofPrefsContract.KEY_PER_APP_PROFILES_JSON] ?: return Result.success(PerAppSpoofConfig())
            return runCatching { json.decodeFromString(PerAppSpoofConfig.serializer(), raw) }
        }

        override suspend fun writePerAppProfiles(config: PerAppSpoofConfig): Result<Unit> {
            for (profile in config.profiles) {
                if (!SpoofValidation.isValidPackageName(profile.packageName)) {
                    return Result.failure(IllegalArgumentException("Invalid package: ${profile.packageName}"))
                }
                for (key in profile.props.keys) {
                    if (!SpoofValidation.isValidBuildPropKey(key)) {
                        return Result.failure(IllegalArgumentException("Invalid prop key: $key"))
                    }
                }
            }
            secureMap[SpoofPrefsContract.KEY_PER_APP_PROFILES_JSON] =
                json.encodeToString(PerAppSpoofConfig.serializer(), config)
            return Result.success(Unit)
        }

        override suspend fun readSystemTweaksState(): Result<SystemTweaksState> = executor.readState()

        override suspend fun applySystemTweak(command: SystemTweakCommand): Result<Unit> = executor.execute(command)

        override suspend fun resetAll(clearPerAppProfiles: Boolean): Result<Unit> {
            writeFeatureFlags(FeatureFlags())
            if (clearPerAppProfiles) writePerAppProfiles(PerAppSpoofConfig())
            return Result.success(Unit)
        }
    }

    @Test
    fun bothBackendVariantsSatisfySharedContract() =
        runTest {
            val priv1 = FakePrivilegeProvider(PrivilegeMode.ROOT)
            val prefs1 = InMemorySpoofPrefsStore(allowWorldReadable = true)
            val backend1 = XposedConfigBackend(prefs1, priv1, hookActiveProvider = { true })

            val priv2 = FakePrivilegeProvider(PrivilegeMode.ROOT)
            val backend2 = FakeSettingsSecureSpoofBackend(priv2)

            assertBackendContract(backend1, expectedKind = SpoofBackendKind.XPOSED_SHARED_PREFS)
            assertBackendContract(backend2, expectedKind = SpoofBackendKind.SETTINGS_SECURE)
        }

    @Test
    fun xposedBackendFallsBackToPrivateStorageGracefullyWhenLSPosedInactive() =
        runTest {
            val priv = FakePrivilegeProvider(PrivilegeMode.STANDARD)
            val prefs = InMemorySpoofPrefsStore(allowWorldReadable = false)
            val backend =
                XposedConfigBackend(
                    prefsStore = prefs,
                    privilegeProvider = priv,
                    hookActiveProvider = { false },
                )

            val health = backend.probeHealth()
            assertFalse(health.hookActive)
            assertFalse(health.worldReadableReady)
            assertEquals(SpoofStorageMode.PRIVATE_FALLBACK, health.storageMode)
            assertTrue(health.writable)

            val flags = FeatureFlags(spoofGooglePhotos = true, disableSecureFlag = true)
            assertTrue(backend.writeFeatureFlags(flags).isSuccess)
            assertEquals(flags, backend.readFeatureFlags().getOrThrow())
            assertTrue(prefs.worldData.isEmpty())
            assertFalse(prefs.draftData.isEmpty())
        }

    @Test
    fun systemTweaksExecutorValidatesSetpropKeysValuesAndPrivilegeModes() =
        runTest {
            val priv = FakePrivilegeProvider(PrivilegeMode.SHIZUKU)
            val executor = SystemTweaksExecutor(priv)

            // Shizuku can toggle settings put, but cannot run setprop.
            assertTrue(executor.execute(SystemTweakCommand.SetRotationSuggestions(false)).isSuccess)
            assertTrue(executor.execute(SystemTweakCommand.SetShowTouches(true)).isSuccess)
            val state = executor.readState().getOrThrow()
            assertEquals(false, state.showRotationSuggestions)
            assertEquals(true, state.showTouches)

            val shizukuSetprop = executor.execute(SystemTweakCommand.SetSystemProp("debug.sf.latch_unsignaled", "1"))
            assertTrue(shizukuSetprop.isFailure)

            // Root allows valid setprop fallback when resetprop is unavailable, and rejects ro.* without resetprop.
            priv.privilegeMode = PrivilegeMode.ROOT
            assertTrue(executor.execute(SystemTweakCommand.SetSystemProp("debug.sf.latch_unsignaled", "1")).isSuccess)
            assertEquals(listOf("setprop", "debug.sf.latch_unsignaled", "1"), priv.executed.last())
            assertTrue(executor.execute(SystemTweakCommand.SetSystemProp("ro.boot.verifiedbootstate", "green")).isFailure)

            // When resetprop is available (Magisk/KSU/APatch), prefer it for both regular and ro.* props.
            priv.resetpropPath = "/data/adb/ksu/bin/resetprop"
            assertTrue(executor.execute(SystemTweakCommand.SetSystemProp("ro.boot.verifiedbootstate", "green")).isSuccess)
            assertEquals(
                listOf("/data/adb/ksu/bin/resetprop", "ro.boot.verifiedbootstate", "green"),
                priv.executed.last(),
            )

            assertTrue(executor.execute(SystemTweakCommand.SetSystemProp("ro.foo;id", "1")).isFailure)
            assertTrue(executor.execute(SystemTweakCommand.SetSystemProp("-x", "1")).isFailure)
            assertTrue(executor.execute(SystemTweakCommand.SetSystemProp("ro..foo", "1")).isFailure)
            assertTrue(executor.execute(SystemTweakCommand.SetSystemProp(".ro.foo", "1")).isFailure)
            assertTrue(executor.execute(SystemTweakCommand.SetSystemProp("ro.foo", "bad\nline")).isFailure)
            assertTrue(executor.execute(SystemTweakCommand.SetSystemProp("ro.foo", "x".repeat(92))).isFailure)
        }

    @Test
    fun androidXposedPrefsStorePromotesPendingDraftOnWriteBeforeRead() =
        runTest {
            val worldPrefs = InMemoryAndroidSharedPreferences()
            val draftPrefs = InMemoryAndroidSharedPreferences()
            var allowWorldReadable = false

            val store =
                AndroidXposedPrefsStore { name, mode ->
                    @Suppress("DEPRECATION")
                    if (mode == Context.MODE_WORLD_READABLE) {
                        if (!allowWorldReadable) {
                            throw SecurityException("MODE_WORLD_READABLE disabled")
                        }
                        worldPrefs
                    } else {
                        assertEquals(SpoofPrefsContract.PRIVATE_DRAFT_PREFS_NAME, name)
                        draftPrefs
                    }
                }
            val priv = FakePrivilegeProvider(PrivilegeMode.STANDARD)
            val backend = XposedConfigBackend(store, priv, hookActiveProvider = { allowWorldReadable })

            // Write feature flags while LSPosed is inactive -> falls back to private draft.
            val flags = FeatureFlags(spoofGooglePhotos = true, spoofNetflix = true)
            assertTrue(backend.writeFeatureFlags(flags).isSuccess)
            assertEquals(SpoofStorageMode.PRIVATE_FALLBACK, backend.probeHealth().storageMode)
            assertFalse(worldPrefs.contains(SpoofPrefsContract.KEY_FEATURE_FLAGS_JSON))

            // Activate LSPosed and write per-app profiles directly before any read/probe.
            allowWorldReadable = true
            val config =
                PerAppSpoofConfig(
                    profiles =
                        listOf(
                            AppSpoofProfile(
                                packageName = "com.example.target",
                                props = mapOf("MODEL" to "Pixel 9 Pro XL"),
                            ),
                        ),
                )
            assertTrue(backend.writePerAppProfiles(config).isSuccess)

            // Both previously drafted FeatureFlags and newly written PerAppSpoofConfig must exist in worldPrefs.
            assertEquals(flags, backend.readFeatureFlags().getOrThrow())
            assertEquals(config.profiles, backend.readPerAppProfiles().getOrThrow().profiles)
            assertTrue(worldPrefs.contains(SpoofPrefsContract.KEY_FEATURE_FLAGS_JSON))
            assertTrue(worldPrefs.contains(SpoofPrefsContract.KEY_PER_APP_PROFILES_JSON))
        }

    private class InMemoryAndroidSharedPreferences : SharedPreferences {
        private val data = linkedMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = data.toMutableMap()

        override fun getString(
            key: String?,
            defValue: String?,
        ): String? = (data[key] as? String) ?: defValue

        override fun getStringSet(
            key: String?,
            defValues: MutableSet<String>?,
        ): MutableSet<String>? = defValues

        override fun getInt(
            key: String?,
            defValue: Int,
        ): Int = (data[key] as? Int) ?: defValue

        override fun getLong(
            key: String?,
            defValue: Long,
        ): Long = (data[key] as? Long) ?: defValue

        override fun getFloat(
            key: String?,
            defValue: Float,
        ): Float = (data[key] as? Float) ?: defValue

        override fun getBoolean(
            key: String?,
            defValue: Boolean,
        ): Boolean = (data[key] as? Boolean) ?: defValue

        override fun contains(key: String?): Boolean = key in data

        override fun edit(): SharedPreferences.Editor =
            object : SharedPreferences.Editor {
                private val pending = linkedMapOf<String, Any?>()
                private var clearAll = false

                override fun putString(
                    key: String?,
                    value: String?,
                ): SharedPreferences.Editor = apply { if (key != null) pending[key] = value }

                override fun putStringSet(
                    key: String?,
                    values: MutableSet<String>?,
                ): SharedPreferences.Editor = apply { if (key != null) pending[key] = values }

                override fun putInt(
                    key: String?,
                    value: Int,
                ): SharedPreferences.Editor = apply { if (key != null) pending[key] = value }

                override fun putLong(
                    key: String?,
                    value: Long,
                ): SharedPreferences.Editor = apply { if (key != null) pending[key] = value }

                override fun putFloat(
                    key: String?,
                    value: Float,
                ): SharedPreferences.Editor = apply { if (key != null) pending[key] = value }

                override fun putBoolean(
                    key: String?,
                    value: Boolean,
                ): SharedPreferences.Editor = apply { if (key != null) pending[key] = value }

                override fun remove(key: String?): SharedPreferences.Editor =
                    apply { if (key != null) pending[key] = null }

                override fun clear(): SharedPreferences.Editor = apply { clearAll = true }

                override fun commit(): Boolean {
                    if (clearAll) data.clear()
                    for ((k, v) in pending) {
                        if (v == null) data.remove(k) else data[k] = v
                    }
                    return true
                }

                override fun apply() {
                    commit()
                }
            }

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit
    }

    private suspend fun assertBackendContract(
        backend: SpoofBackend,
        expectedKind: SpoofBackendKind,
    ) {
        val health = backend.probeHealth()
        assertEquals(expectedKind, health.backendKind)
        assertTrue(health.writable)
        assertTrue(backend.isHookActive())

        val flags =
            FeatureFlags(
                spoofGooglePhotos = true,
                spoofNetflix = true,
                unlockTftMobileFps = true,
                disableSecureFlag = true,
            )
        assertTrue(backend.writeFeatureFlags(flags).isSuccess)
        assertEquals(flags, backend.readFeatureFlags().getOrThrow())

        val invalidKeyConfig =
            PerAppSpoofConfig(
                profiles =
                    listOf(
                        AppSpoofProfile(
                            packageName = "com.example.game",
                            props = mapOf("invalid_lowercase" to "X"),
                        ),
                    ),
            )
        assertTrue(backend.writePerAppProfiles(invalidKeyConfig).isFailure)

        val validConfig =
            PerAppSpoofConfig(
                profiles =
                    listOf(
                        AppSpoofProfile(
                            packageName = "com.example.game",
                            enabled = true,
                            presetName = "ASUS ROG Phone 8 Pro",
                            props = mapOf("MODEL" to "ASUS_AI2401", "MANUFACTURER" to "asus"),
                        ),
                    ),
            )
        assertTrue(backend.writePerAppProfiles(validConfig).isSuccess)
        assertEquals(validConfig.profiles, backend.readPerAppProfiles().getOrThrow().profiles)

        assertTrue(backend.applySystemTweak(SystemTweakCommand.SetRotationSuggestions(true)).isSuccess)
        assertTrue(backend.applySystemTweak(SystemTweakCommand.SetShowTouches(false)).isSuccess)
        val tweaksState = backend.readSystemTweaksState().getOrThrow()
        assertEquals(true, tweaksState.showRotationSuggestions)
        assertEquals(false, tweaksState.showTouches)

        assertTrue(backend.resetAll(clearPerAppProfiles = false).isSuccess)
        assertEquals(FeatureFlags(), backend.readFeatureFlags().getOrThrow())
        assertEquals(1, backend.readPerAppProfiles().getOrThrow().profiles.size)

        assertTrue(backend.resetAll(clearPerAppProfiles = true).isSuccess)
        assertTrue(backend.readPerAppProfiles().getOrThrow().profiles.isEmpty())
    }
}
