package com.prismkit.toolbox.backend

import android.content.Context
import android.content.SharedPreferences
import com.prismkit.toolbox.model.AppSpoofProfile
import com.prismkit.toolbox.model.FeatureFlags
import com.prismkit.toolbox.model.PerAppSpoofConfig
import com.prismkit.toolbox.model.PrivilegeMode
import com.prismkit.toolbox.model.SpoofBackendHealth
import com.prismkit.toolbox.model.SpoofBackendKind
import com.prismkit.toolbox.model.SpoofPrefsContract
import com.prismkit.toolbox.model.SpoofStorageMode
import com.prismkit.toolbox.model.SpoofValidation
import com.prismkit.toolbox.model.SystemTweakCommand
import com.prismkit.toolbox.model.SystemTweaksState
import com.prismkit.toolbox.privilege.PrivilegeProvider
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/** Abstraction over module SharedPreferences so `XposedConfigBackend` stays contract-testable on JVM. */
interface SpoofPrefsStore {
    fun storageMode(): SpoofStorageMode

    fun isWorldReadableReady(): Boolean

    fun readString(
        key: String,
        defaultValue: String = "",
    ): String

    fun writeEntries(entries: Map<String, String>): Result<SpoofStorageMode>
}

/**
 * Opens `MODE_WORLD_READABLE` module SharedPreferences inside `runCatching` and transparently falls back
 * to `MODE_PRIVATE` draft storage when LSPosed's New XSharedPreferences hook is inactive (so opening
 * PrismKit never throws `SecurityException`). Once `MODE_WORLD_READABLE` becomes accessible, pending
 * draft entries are promoted automatically.
 */
class AndroidXposedPrefsStore(
    private val prefsProvider: (name: String, mode: Int) -> SharedPreferences,
) : SpoofPrefsStore {
    constructor(context: Context) : this({ name, mode ->
        context.applicationContext.getSharedPreferences(name, mode)
    })

    private val lock = Any()

    @Volatile
    private var lastMode: SpoofStorageMode = SpoofStorageMode.UNAVAILABLE

    override fun storageMode(): SpoofStorageMode {
        synchronized(lock) {
            val world = openWorldReadable()
            lastMode =
                if (world != null) {
                    promoteDraftIfNeeded(world)
                    SpoofStorageMode.WORLD_READABLE
                } else {
                    SpoofStorageMode.PRIVATE_FALLBACK
                }
            return lastMode
        }
    }

    override fun isWorldReadableReady(): Boolean = storageMode() == SpoofStorageMode.WORLD_READABLE

    override fun readString(
        key: String,
        defaultValue: String,
    ): String {
        synchronized(lock) {
            val world = openWorldReadable()
            if (world != null) {
                promoteDraftIfNeeded(world)
                return world.getString(key, defaultValue) ?: defaultValue
            }
            return openPrivateDraft().getString(key, defaultValue) ?: defaultValue
        }
    }

    override fun writeEntries(entries: Map<String, String>): Result<SpoofStorageMode> =
        synchronized(lock) {
            runCatching {
                val draft = openPrivateDraft()
                val world = openWorldReadable()
                if (world != null) {
                    val promoted = promoteDraftIfNeeded(world)
                    if (!commitEntries(world, entries)) {
                        throw IOException("Failed to commit world-readable spoof preferences")
                    }
                    // Keep pendingSync=true if prior draft promotion failed so the next pass retries it.
                    commitEntries(draft, entries, pendingSync = !promoted)
                    lastMode = SpoofStorageMode.WORLD_READABLE
                    SpoofStorageMode.WORLD_READABLE
                } else {
                    if (!commitEntries(draft, entries, pendingSync = true)) {
                        throw IOException("Failed to commit private draft spoof preferences")
                    }
                    lastMode = SpoofStorageMode.PRIVATE_FALLBACK
                    SpoofStorageMode.PRIVATE_FALLBACK
                }
            }
        }

    private fun commitEntries(
        prefs: SharedPreferences,
        entries: Map<String, String>,
        pendingSync: Boolean? = null,
    ): Boolean =
        prefs.edit().apply {
            putInt(SpoofPrefsContract.KEY_SCHEMA_VERSION, SpoofPrefsContract.CURRENT_SCHEMA_VERSION)
            for ((k, v) in entries) {
                putString(k, v)
            }
            if (pendingSync != null) {
                putBoolean(KEY_DRAFT_PENDING_SYNC, pendingSync)
            }
        }.commit()

    private fun openWorldReadable(): SharedPreferences? =
        runCatching {
            @Suppress("DEPRECATION", "WorldReadableFiles")
            prefsProvider(SpoofPrefsContract.PREFS_NAME, Context.MODE_WORLD_READABLE)
        }.getOrNull()

    private fun openPrivateDraft(): SharedPreferences =
        prefsProvider(SpoofPrefsContract.PRIVATE_DRAFT_PREFS_NAME, Context.MODE_PRIVATE)

    private fun promoteDraftIfNeeded(world: SharedPreferences): Boolean {
        val draft = openPrivateDraft()
        if (!draft.getBoolean(KEY_DRAFT_PENDING_SYNC, false)) return true
        val copied =
            world.edit().apply {
                putInt(SpoofPrefsContract.KEY_SCHEMA_VERSION, SpoofPrefsContract.CURRENT_SCHEMA_VERSION)
                draft.getString(SpoofPrefsContract.KEY_FEATURE_FLAGS_JSON, null)?.let {
                    putString(SpoofPrefsContract.KEY_FEATURE_FLAGS_JSON, it)
                }
                draft.getString(SpoofPrefsContract.KEY_PER_APP_PROFILES_JSON, null)?.let {
                    putString(SpoofPrefsContract.KEY_PER_APP_PROFILES_JSON, it)
                }
            }.commit()
        if (!copied) return false
        draft.edit().putBoolean(KEY_DRAFT_PENDING_SYNC, false).commit()
        return true
    }

    private companion object {
        const val KEY_DRAFT_PENDING_SYNC = "draft_pending_sync"
    }
}

/**
 * Variant 1 [SpoofBackend] backed by YukiHook `MODE_WORLD_READABLE` SharedPreferences (with safe
 * `MODE_PRIVATE` draft fallback when LSPosed is inactive) and [SystemTweaksExecutor].
 */
class XposedConfigBackend(
    private val prefsStore: SpoofPrefsStore,
    private val privilegeProvider: PrivilegeProvider,
    private val hookActiveProvider: () -> Boolean,
    private val frameworkInfoProvider: () -> Pair<String?, Int> = { null to -1 },
    private val tweaksExecutor: SystemTweaksExecutor = SystemTweaksExecutor(privilegeProvider),
) : SpoofBackend {
    private val ioMutex = Mutex()

    override suspend fun probeHealth(): SpoofBackendHealth =
        withLockedIo {
            val storageMode = prefsStore.storageMode()
            val worldReady = storageMode == SpoofStorageMode.WORLD_READABLE
            val hookActive = runCatching { hookActiveProvider() }.getOrDefault(false)
            val (fwName, fwApi) = runCatching { frameworkInfoProvider() }.getOrDefault(null to -1)
            val privStatus = privilegeProvider.detectStatus()
            val tweaksOk =
                privStatus.activeMode == PrivilegeMode.ROOT ||
                    privStatus.activeMode == PrivilegeMode.SHIZUKU
            val setpropOk = privStatus.activeMode == PrivilegeMode.ROOT && privStatus.rootGranted

            val diagnostics =
                when {
                    hookActive && worldReady ->
                        "LSPosed active (${fwName ?: "Xposed"} API ${if (fwApi > 0) fwApi else 82}); world-readable config ready."
                    worldReady ->
                        "World-readable prefs ready, self-hook inactive (scope com.prismkit.toolbox in LSPosed to verify)."
                    else ->
                        "LSPosed inactive or XSharedPreferences unavailable; saving to private draft storage until enabled."
                }

            SpoofBackendHealth(
                backendKind = SpoofBackendKind.XPOSED_SHARED_PREFS,
                hookActive = hookActive,
                storageMode = storageMode,
                writable = true,
                worldReadableReady = worldReady,
                frameworkName = fwName,
                frameworkApiVersion = fwApi,
                systemTweaksSupported = tweaksOk,
                setpropSupported = setpropOk,
                diagnosticsMessage = diagnostics,
            )
        }

    override suspend fun isHookActive(): Boolean =
        withContext(Dispatchers.IO) {
            runCatching { hookActiveProvider() }.getOrDefault(false)
        }

    override suspend fun readFeatureFlags(): Result<FeatureFlags> =
        readJsonEntry(SpoofPrefsContract.KEY_FEATURE_FLAGS_JSON, FeatureFlags()) {
            JSON.decodeFromString(FeatureFlags.serializer(), it)
        }

    override suspend fun writeFeatureFlags(flags: FeatureFlags): Result<Unit> =
        withLockedIo {
            val encoded = JSON.encodeToString(FeatureFlags.serializer(), flags)
            prefsStore.writeEntries(mapOf(SpoofPrefsContract.KEY_FEATURE_FLAGS_JSON to encoded)).map {}
        }

    override suspend fun readPerAppProfiles(): Result<PerAppSpoofConfig> =
        readJsonEntry(SpoofPrefsContract.KEY_PER_APP_PROFILES_JSON, PerAppSpoofConfig()) {
            JSON.decodeFromString(PerAppSpoofConfig.serializer(), it)
        }

    override suspend fun writePerAppProfiles(config: PerAppSpoofConfig): Result<Unit> =
        withLockedIo {
            val validated =
                validateAndNormalizeConfig(config)
                    .getOrElse { return@withLockedIo Result.failure(it) }
            val encoded = JSON.encodeToString(PerAppSpoofConfig.serializer(), validated)
            prefsStore.writeEntries(mapOf(SpoofPrefsContract.KEY_PER_APP_PROFILES_JSON to encoded)).map {}
        }

    override suspend fun readSystemTweaksState(): Result<SystemTweaksState> = tweaksExecutor.readState()

    override suspend fun applySystemTweak(command: SystemTweakCommand): Result<Unit> = tweaksExecutor.execute(command)

    override suspend fun resetAll(clearPerAppProfiles: Boolean): Result<Unit> =
        withLockedIo {
            val entries = linkedMapOf<String, String>()
            entries[SpoofPrefsContract.KEY_FEATURE_FLAGS_JSON] =
                JSON.encodeToString(FeatureFlags.serializer(), FeatureFlags())
            if (clearPerAppProfiles) {
                entries[SpoofPrefsContract.KEY_PER_APP_PROFILES_JSON] =
                    JSON.encodeToString(PerAppSpoofConfig.serializer(), PerAppSpoofConfig())
            }
            prefsStore.writeEntries(entries).map {}
        }

    private suspend inline fun <T> withLockedIo(crossinline block: suspend () -> T): T =
        ioMutex.withLock {
            withContext(Dispatchers.IO) { block() }
        }

    private suspend inline fun <T> readJsonEntry(
        key: String,
        defaultValue: T,
        crossinline decode: (String) -> T,
    ): Result<T> =
        withLockedIo {
            val raw = prefsStore.readString(key, "")
            if (raw.isBlank()) Result.success(defaultValue) else runCatching { decode(raw) }
        }

    private fun validateAndNormalizeConfig(config: PerAppSpoofConfig): Result<PerAppSpoofConfig> =
        runCatching {
            val normalizedByPackage = linkedMapOf<String, AppSpoofProfile>()
            for (profile in config.profiles) {
                val pkg = profile.packageName.trim()
                require(SpoofValidation.isValidPackageName(pkg)) {
                    "Invalid package name: '${profile.packageName}'"
                }
                val cleanedProps =
                    cleanPropsMap(
                        source = profile.props,
                        isKeyValid = SpoofValidation::isValidBuildPropKey,
                        isValueValid = SpoofValidation::isValidPropValue,
                        keyError = { rawKey -> "Invalid Build prop key '$rawKey' for $pkg (must match ^[A-Z0-9_]+$)" },
                        valueError = { key -> "Invalid value for Build prop '$key' on $pkg" },
                    )
                val cleanedSysProps =
                    cleanPropsMap(
                        source = profile.systemProps,
                        isKeyValid = SpoofValidation::isValidSystemPropKey,
                        isValueValid = SpoofValidation::isValidSystemPropValue,
                        keyError = { rawKey -> "Invalid system property key '$rawKey' for $pkg" },
                        valueError = { key -> "Invalid system property value for '$key' on $pkg" },
                    )
                normalizedByPackage[pkg] =
                    profile.copy(
                        packageName = pkg,
                        presetName = profile.presetName.trim(),
                        props = cleanedProps,
                        systemProps = cleanedSysProps,
                    )
            }
            PerAppSpoofConfig(
                schemaVersion = SpoofPrefsContract.CURRENT_SCHEMA_VERSION,
                profiles = normalizedByPackage.values.toList(),
            )
        }

    private inline fun cleanPropsMap(
        source: Map<String, String>,
        isKeyValid: (String) -> Boolean,
        isValueValid: (String) -> Boolean,
        keyError: (String) -> String,
        valueError: (String) -> String,
    ): Map<String, String> {
        val cleaned = linkedMapOf<String, String>()
        for ((rawKey, value) in source) {
            val key = rawKey.trim()
            require(isKeyValid(key)) { keyError(rawKey) }
            require(isValueValid(value)) { valueError(key) }
            cleaned[key] = value
        }
        return cleaned
    }

    companion object {
        private val JSON =
            Json {
                ignoreUnknownKeys = true
                encodeDefaults = true
            }

        fun create(
            context: Context,
            privilegeProvider: PrivilegeProvider,
            hookActiveProvider: () -> Boolean,
            frameworkInfoProvider: () -> Pair<String?, Int> = { null to -1 },
        ): XposedConfigBackend =
            XposedConfigBackend(
                prefsStore = AndroidXposedPrefsStore(context),
                privilegeProvider = privilegeProvider,
                hookActiveProvider = hookActiveProvider,
                frameworkInfoProvider = frameworkInfoProvider,
            )
    }
}
