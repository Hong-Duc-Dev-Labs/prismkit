package com.prismkit.toolbox.backend

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.prismkit.toolbox.model.KeyboxSummary
import com.prismkit.toolbox.model.PifProfile
import com.prismkit.toolbox.model.RemoteAppPropPreset
import com.prismkit.toolbox.model.RemoteDevicePreset
import com.prismkit.toolbox.model.RemoteSyncConfig
import com.prismkit.toolbox.model.RemoteSyncStatus
import com.prismkit.toolbox.model.SecurityPatchConfig
import com.prismkit.toolbox.model.SecurityPatchSource
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.time.Clock
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

interface RemoteSyncConfigStore {
    val configFlow: Flow<RemoteSyncConfig>

    suspend fun read(): RemoteSyncConfig

    suspend fun update(transform: (RemoteSyncConfig) -> RemoteSyncConfig): RemoteSyncConfig
}

private val Context.remoteSyncPreferencesDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "prismkit_remote_sync",
)

class DataStoreRemoteSyncConfigStore(
    private val dataStore: DataStore<Preferences>,
) : RemoteSyncConfigStore {
    constructor(context: Context) : this(context.applicationContext.remoteSyncPreferencesDataStore)

    override val configFlow: Flow<RemoteSyncConfig> =
        dataStore.data
            .catch { exception ->
                if (exception is IOException) {
                    emit(emptyPreferences())
                } else {
                    throw exception
                }
            }.map(::mapPreferences)

    override suspend fun read(): RemoteSyncConfig = configFlow.first()

    override suspend fun update(transform: (RemoteSyncConfig) -> RemoteSyncConfig): RemoteSyncConfig {
        val updated =
            dataStore.edit { prefs ->
                val current = mapPreferences(prefs)
                val next = transform(current)
                prefs[KEY_BASE_URL] = next.baseUrl
                prefs[KEY_AUTO_UPDATE_PIF] = next.autoUpdatePif
                prefs[KEY_AUTO_UPDATE_KEYBOX] = next.autoUpdateKeybox
                prefs[KEY_AUTO_UPDATE_PATCH] = next.autoUpdatePatch
                prefs[KEY_LAST_DATE_VERSION] = next.lastDateVersion
            }
        return mapPreferences(updated)
    }

    private fun mapPreferences(prefs: Preferences): RemoteSyncConfig =
        RemoteSyncConfig(
            baseUrl = prefs[KEY_BASE_URL] ?: "",
            autoUpdatePif = prefs[KEY_AUTO_UPDATE_PIF] ?: false,
            autoUpdateKeybox = prefs[KEY_AUTO_UPDATE_KEYBOX] ?: false,
            autoUpdatePatch = prefs[KEY_AUTO_UPDATE_PATCH] ?: false,
            lastDateVersion = prefs[KEY_LAST_DATE_VERSION] ?: "",
        )

    private companion object {
        val KEY_BASE_URL = stringPreferencesKey("base_url")
        val KEY_AUTO_UPDATE_PIF = booleanPreferencesKey("auto_update_pif")
        val KEY_AUTO_UPDATE_KEYBOX = booleanPreferencesKey("auto_update_keybox")
        val KEY_AUTO_UPDATE_PATCH = booleanPreferencesKey("auto_update_patch")
        val KEY_LAST_DATE_VERSION = stringPreferencesKey("last_date_version")
    }
}

class InMemoryRemoteSyncConfigStore(
    initial: RemoteSyncConfig = RemoteSyncConfig(),
) : RemoteSyncConfigStore {
    private val mutex = Mutex()
    private val state = MutableStateFlow(initial)

    override val configFlow: Flow<RemoteSyncConfig> = state.asStateFlow()

    override suspend fun read(): RemoteSyncConfig = mutex.withLock { state.value }

    override suspend fun update(transform: (RemoteSyncConfig) -> RemoteSyncConfig): RemoteSyncConfig =
        mutex.withLock {
            val next = transform(state.value)
            state.value = next
            next
        }
}

/**
 * Fetches, schema-validates, and caches remote data compatible with Kaorios `Toolbox-data`
 * (`date-update.txt`, `Pif-props.json`, `device-model.json`, `app-props.json`, optional `Keybox.xml`).
 *
 * Enforces HTTPS (unless [allowHttpForTesting] is true), disables SSL downgrade redirects,
 * caps payload sizes, and validates every schema before writing cache or applying to backend.
 */
class RemoteDataSyncService(
    private val configStore: RemoteSyncConfigStore,
    private val cacheDir: File,
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val allowHttpForTesting: Boolean = false,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val syncMutex = Mutex()
    private val _config = MutableStateFlow(RemoteSyncConfig())
    val config: StateFlow<RemoteSyncConfig> = _config.asStateFlow()

    private val _status = MutableStateFlow(RemoteSyncStatus())
    val status: StateFlow<RemoteSyncStatus> = _status.asStateFlow()

    suspend fun initialize(): RemoteSyncStatus =
        syncMutex.withLock {
            val cfg = configStore.read()
            _config.value = cfg
            val refreshed = buildStatusFromCache(cfg, existing = _status.value)
            _status.value = refreshed
            refreshed
        }

    suspend fun updateConfig(transform: (RemoteSyncConfig) -> RemoteSyncConfig): Result<RemoteSyncConfig> =
        syncMutex.withLock {
            val previous = configStore.read()
            val candidate = transform(previous)
            val normalizedUrl =
                if (candidate.baseUrl.isBlank()) {
                    ""
                } else {
                    validateBaseUrl(candidate.baseUrl, allowHttpForTesting)
                        .getOrElse { return@withLock Result.failure(it) }
                        .toString()
                }
            val urlChanged = normalizedUrl != previous.baseUrl
            val cleaned =
                candidate.copy(
                    baseUrl = normalizedUrl,
                    lastDateVersion = if (urlChanged) "" else candidate.lastDateVersion,
                )
            val saved = configStore.update { cleaned }
            _config.value = saved
            val currentStatus = _status.value
            val nextRemoteVersion = if (urlChanged) null else currentStatus.remoteDateVersion
            _status.value =
                buildStatusFromCache(
                    config = saved,
                    existing =
                        currentStatus.copy(
                            remoteDateVersion = nextRemoteVersion,
                            updateAvailable = isUpdateAvailable(saved.lastDateVersion, nextRemoteVersion),
                            lastCheckedEpochMs = if (urlChanged) 0L else currentStatus.lastCheckedEpochMs,
                            lastSyncedEpochMs = if (urlChanged) 0L else currentStatus.lastSyncedEpochMs,
                            lastError = null,
                        ),
                )
            Result.success(saved)
        }

    suspend fun checkForUpdates(): Result<RemoteSyncStatus> =
        syncMutex.withLock {
            val cfg = configStore.read()
            _config.value = cfg
            val baseUrl =
                validateBaseUrl(cfg.baseUrl, allowHttpForTesting)
                    .getOrElse { err ->
                        val next = buildStatusFromCache(cfg, _status.value.copy(lastError = err.message))
                        _status.value = next
                        return@withLock Result.failure(err)
                    }

            val result =
                runCatching {
                    val dateUrl = baseUrl.newBuilder().addPathSegment(FILE_DATE_UPDATE).build()
                    val remoteText =
                        fetchBoundedText(dateUrl, MAX_DATE_BYTES, allowMissing = false)
                            .getOrThrow()
                            ?: throw IOException("Empty response for $FILE_DATE_UPDATE")
                    parseDateVersion(remoteText).getOrThrow()
                }

            return@withLock result.fold(
                onSuccess = { remoteVersion ->
                    val now = clock.millis()
                    val next =
                        buildStatusFromCache(
                            config = cfg,
                            existing =
                                _status.value.copy(
                                    remoteDateVersion = remoteVersion,
                                    updateAvailable = isUpdateAvailable(cfg.lastDateVersion, remoteVersion),
                                    lastCheckedEpochMs = now,
                                    lastError = null,
                                ),
                        )
                    _status.value = next
                    Result.success(next)
                },
                onFailure = { err ->
                    if (err is CancellationException) throw err
                    val next =
                        buildStatusFromCache(
                            config = cfg,
                            existing =
                                _status.value.copy(
                                    lastCheckedEpochMs = clock.millis(),
                                    lastError = err.message ?: "Failed to check remote updates",
                                ),
                        )
                    _status.value = next
                    Result.failure(err)
                },
            )
        }

    suspend fun syncNow(applyToBackend: IntegrityBackend? = null): Result<RemoteSyncStatus> =
        syncMutex.withLock {
            val cfg = configStore.read()
            _config.value = cfg
            val baseUrl =
                validateBaseUrl(cfg.baseUrl, allowHttpForTesting)
                    .getOrElse { err ->
                        val next = buildStatusFromCache(cfg, _status.value.copy(lastError = err.message))
                        _status.value = next
                        return@withLock Result.failure(err)
                    }

            val syncOutcome =
                runCatching {
                    val willApply =
                        applyToBackend != null &&
                            (cfg.autoUpdatePif || cfg.autoUpdatePatch || cfg.autoUpdateKeybox)
                    if (willApply) {
                        val health = applyToBackend.probeHealth()
                        if (!health.writable) {
                            throw SecurityException(
                                health.diagnosticsMessage ?: "Integrity backend is not writable",
                            )
                        }
                    }

                    val dateRaw =
                        fetchBoundedText(
                            url = baseUrl.newBuilder().addPathSegment(FILE_DATE_UPDATE).build(),
                            maxBytes = MAX_DATE_BYTES,
                            allowMissing = true,
                        ).getOrThrow()
                    val remoteDate = dateRaw?.let { parseDateVersion(it).getOrThrow() }

                    val pifRaw =
                        fetchBoundedText(
                            url = baseUrl.newBuilder().addPathSegment(FILE_PIF_PROPS).build(),
                            maxBytes = MAX_JSON_BYTES,
                            allowMissing = false,
                        ).getOrThrow()
                            ?: throw IOException("Remote $FILE_PIF_PROPS returned empty body")
                    val pifProfile = PifProfileCodec.parseJson(pifRaw).getOrThrow()
                    val validatedPif = PifProfileCodec.validate(pifProfile).getOrThrow()

                    val deviceModelsRaw =
                        fetchBoundedText(
                            url = baseUrl.newBuilder().addPathSegment(FILE_DEVICE_MODEL).build(),
                            maxBytes = MAX_JSON_BYTES,
                            allowMissing = true,
                        ).getOrThrow()
                    val parsedDevicePresets = deviceModelsRaw?.let { parseDeviceModelsJson(it).getOrThrow() }

                    val appPropsRaw =
                        fetchBoundedText(
                            url = baseUrl.newBuilder().addPathSegment(FILE_APP_PROPS).build(),
                            maxBytes = MAX_JSON_BYTES,
                            allowMissing = true,
                        ).getOrThrow()
                    val parsedAppPresets = appPropsRaw?.let { parseAppPropsJson(it).getOrThrow() }

                    var fetchedKeyboxXml: String? = null
                    var fetchedKeyboxSummary: KeyboxSummary? = null
                    if (cfg.autoUpdateKeybox) {
                        val keyboxRaw =
                            fetchBoundedText(
                                url = baseUrl.newBuilder().addPathSegment(FILE_KEYBOX_XML).build(),
                                maxBytes = KeyboxXmlValidator.MAX_KEYBOX_BYTES,
                                allowMissing = true,
                            ).getOrThrow()
                        if (keyboxRaw != null) {
                            val summary = KeyboxXmlValidator.validate(keyboxRaw)
                            if (!summary.valid) {
                                throw IllegalArgumentException(
                                    summary.parseError ?: "Remote $FILE_KEYBOX_XML failed validation",
                                )
                            }
                            fetchedKeyboxXml = keyboxRaw
                            fetchedKeyboxSummary = summary
                        }
                    }

                    // Persist validated files atomically only after every requested file passed validation.
                    writeCacheAtomically(FILE_PIF_PROPS, PifProfileCodec.formatJson(validatedPif), ownerOnly = false)
                    if (deviceModelsRaw != null && parsedDevicePresets != null) {
                        writeCacheAtomically(FILE_DEVICE_MODEL, deviceModelsRaw, ownerOnly = false)
                    }
                    if (appPropsRaw != null && parsedAppPresets != null) {
                        writeCacheAtomically(FILE_APP_PROPS, appPropsRaw, ownerOnly = false)
                    }
                    if (fetchedKeyboxXml != null) {
                        writeCacheAtomically(FILE_KEYBOX_XML, fetchedKeyboxXml, ownerOnly = true)
                    }

                    var appliedError: Throwable? = null
                    if (applyToBackend != null) {
                        appliedError =
                            applySyncedPayload(
                                cfg = cfg,
                                backend = applyToBackend,
                                pifProfile = validatedPif,
                                keyboxXml = fetchedKeyboxXml,
                            )
                    }

                    if (appliedError != null) {
                        val updatedStatus =
                            buildStatusFromCache(
                                config = cfg,
                                existing =
                                    _status.value.copy(
                                        remoteDateVersion = remoteDate ?: _status.value.remoteDateVersion,
                                        lastCheckedEpochMs = clock.millis(),
                                        cachedKeyboxSummary = fetchedKeyboxSummary ?: _status.value.cachedKeyboxSummary,
                                        lastError = appliedError.message ?: "Failed to apply synced data to backend",
                                    ),
                            )
                        _status.value = updatedStatus
                        throw appliedError
                    }

                    val nextDate = remoteDate ?: cfg.lastDateVersion
                    val updatedCfg =
                        if (nextDate != cfg.lastDateVersion) {
                            configStore.update { it.copy(lastDateVersion = nextDate) }
                        } else {
                            cfg
                        }
                    _config.value = updatedCfg

                    val now = clock.millis()
                    val finalStatus =
                        buildStatusFromCache(
                            config = updatedCfg,
                            existing =
                                _status.value.copy(
                                    remoteDateVersion = remoteDate,
                                    updateAvailable = false,
                                    lastCheckedEpochMs = now,
                                    lastSyncedEpochMs = now,
                                    cachedKeyboxSummary = fetchedKeyboxSummary ?: _status.value.cachedKeyboxSummary,
                                    lastError = null,
                                ),
                        )
                    _status.value = finalStatus
                    finalStatus
                }

            return@withLock syncOutcome.fold(
                onSuccess = { Result.success(it) },
                onFailure = { err ->
                    if (err is CancellationException) throw err
                    val next =
                        buildStatusFromCache(
                            config = cfg,
                            existing = _status.value.copy(lastError = err.message ?: "Remote sync failed"),
                        )
                    _status.value = next
                    Result.failure(err)
                },
            )
        }

    suspend fun readCachedPifProfile(): PifProfile? =
        readCachedFile(FILE_PIF_PROPS) { PifProfileCodec.parseJson(it).getOrNull() }

    suspend fun readCachedKeyboxXml(): String? =
        readCachedFile(FILE_KEYBOX_XML) { text ->
            if (KeyboxXmlValidator.validate(text).valid) text else null
        }

    suspend fun readCachedDevicePresets(): List<RemoteDevicePreset> =
        readCachedFile(FILE_DEVICE_MODEL) { parseDeviceModelsJson(it).getOrNull() }.orEmpty()

    suspend fun readCachedAppPropPresets(): List<RemoteAppPropPreset> =
        readCachedFile(FILE_APP_PROPS) { parseAppPropsJson(it).getOrNull() }.orEmpty()

    private suspend fun <T> readCachedFile(
        fileName: String,
        parse: (String) -> T?,
    ): T? =
        withContext(Dispatchers.IO) {
            val file = File(cacheDir, fileName)
            if (!file.isFile) return@withContext null
            parse(file.readText(Charsets.UTF_8))
        }

    private suspend fun applySyncedPayload(
        cfg: RemoteSyncConfig,
        backend: IntegrityBackend,
        pifProfile: PifProfile,
        keyboxXml: String?,
    ): Throwable? {
        if (cfg.autoUpdatePif) {
            backend.writePifProfile(pifProfile).onFailure { return it }
        }
        if (cfg.autoUpdatePatch && pifProfile.securityPatch.isNotBlank()) {
            val normalizedPatch =
                SecurityPatchValidator.normalizeFromPif(pifProfile.securityPatch)
                    .getOrElse { return it }
            val currentPatch = backend.readSecurityPatch().getOrElse { return it }
            val updatedPatch =
                currentPatch.copy(
                    all = normalizedPatch,
                    source = SecurityPatchSource.FROM_PIF,
                )
            backend.writeSecurityPatch(updatedPatch).onFailure { return it }
        }
        if (cfg.autoUpdateKeybox && keyboxXml != null) {
            backend.writeKeyboxXml(keyboxXml).onFailure { return it }
        }
        return null
    }

    private suspend fun buildStatusFromCache(
        config: RemoteSyncConfig,
        existing: RemoteSyncStatus,
    ): RemoteSyncStatus =
        withContext(Dispatchers.IO) {
            val pifValid = File(cacheDir, FILE_PIF_PROPS).let { it.isFile && readCachedPifProfile() != null }
            val deviceCount = readCachedDevicePresets().size
            val appCount = readCachedAppPropPresets().size
            val keyboxFile = File(cacheDir, FILE_KEYBOX_XML)
            val keyboxSummary =
                if (keyboxFile.isFile) {
                    KeyboxXmlValidator.validate(keyboxFile.readText(Charsets.UTF_8))
                } else {
                    null
                }

            existing.copy(
                configured = config.baseUrl.isNotBlank(),
                localDateVersion = config.lastDateVersion,
                updateAvailable = isUpdateAvailable(config.lastDateVersion, existing.remoteDateVersion),
                cachedPifAvailable = pifValid,
                cachedDeviceModelsCount = deviceCount,
                cachedAppPropsCount = appCount,
                cachedKeyboxSummary = keyboxSummary,
            )
        }

    private suspend fun fetchBoundedText(
        url: HttpUrl,
        maxBytes: Int,
        allowMissing: Boolean,
    ): Result<String?> =
        withContext(Dispatchers.IO) {
            runCatching {
                val request =
                    Request.Builder()
                        .url(url)
                        .header("Accept", "application/json, text/plain, application/xml, */*;q=0.8")
                        .get()
                        .build()

                httpClient.newCall(request).execute().use { response ->
                    if (!allowHttpForTesting && !response.request.url.isHttps) {
                        throw SecurityException("Refusing non-HTTPS response URL: ${response.request.url}")
                    }
                    if (response.code == 404 && allowMissing) {
                        return@use null
                    }
                    if (!response.isSuccessful) {
                        throw IOException("HTTP ${response.code} fetching ${url.encodedPath}")
                    }
                    val body = response.body ?: throw IOException("Empty HTTP body for ${url.encodedPath}")
                    val contentLength = body.contentLength()
                    if (contentLength > maxBytes) {
                        throw IOException("Response for ${url.encodedPath} exceeds $maxBytes byte limit")
                    }
                    val bytes = readBoundedStream(body.byteStream(), maxBytes)
                    bytes.toString(Charsets.UTF_8)
                }
            }
        }

    private fun readBoundedStream(
        stream: java.io.InputStream,
        maxBytes: Int,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val read = stream.read(buf)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
                throw IOException("Remote payload exceeds $maxBytes byte limit")
            }
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }

    private suspend fun writeCacheAtomically(
        fileName: String,
        content: String,
        ownerOnly: Boolean,
    ) = withContext(Dispatchers.IO) {
        if (!cacheDir.exists() && !cacheDir.mkdirs() && !cacheDir.exists()) {
            throw IOException("Unable to create remote sync cache directory")
        }
        val target = File(cacheDir, fileName)
        val tmp = File(cacheDir, "$fileName.${UUID.randomUUID()}.tmp")
        try {
            if (ownerOnly) {
                tmp.createNewFile()
                setOwnerOnlyPermissions(tmp)
            }
            FileOutputStream(tmp).use { out ->
                out.write(content.toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            if (!tmp.renameTo(target)) {
                if (ownerOnly) {
                    target.createNewFile()
                    setOwnerOnlyPermissions(target)
                }
                FileOutputStream(target).use { out ->
                    out.write(content.toByteArray(Charsets.UTF_8))
                    out.fd.sync()
                }
                tmp.delete()
            }
            if (ownerOnly) setOwnerOnlyPermissions(target)
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    private fun setOwnerOnlyPermissions(file: File) {
        file.setReadable(false, false)
        file.setWritable(false, false)
        file.setExecutable(false, false)
        file.setReadable(true, true)
        file.setWritable(true, true)
    }

    companion object {
        const val FILE_DATE_UPDATE = "date-update.txt"
        const val FILE_PIF_PROPS = "Pif-props.json"
        const val FILE_DEVICE_MODEL = "device-model.json"
        const val FILE_APP_PROPS = "app-props.json"
        const val FILE_KEYBOX_XML = "Keybox.xml"

        private const val MAX_DATE_BYTES = 4 * 1024
        private const val MAX_JSON_BYTES = 2 * 1024 * 1024

        private val DATE_TOKEN_REGEX = Regex("^[A-Za-z0-9._:-]{1,64}$")
        private val SYNC_JSON = Json { ignoreUnknownKeys = true }

        private val DATE_FORMATTERS =
            listOf(
                DateTimeFormatter.ofPattern("uuuuMMdd", Locale.ROOT).withResolverStyle(ResolverStyle.STRICT),
                DateTimeFormatter.ofPattern("uuuu-MM-dd", Locale.ROOT).withResolverStyle(ResolverStyle.STRICT),
                DateTimeFormatter.ofPattern("uuuu.MM.dd", Locale.ROOT).withResolverStyle(ResolverStyle.STRICT),
            )

        fun create(context: Context): RemoteDataSyncService {
            val appCtx = context.applicationContext
            return RemoteDataSyncService(
                configStore = DataStoreRemoteSyncConfigStore(appCtx),
                cacheDir = File(appCtx.noBackupFilesDir, "remote_sync_cache"),
            )
        }

        fun defaultHttpClient(): OkHttpClient =
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .callTimeout(30, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(false)
                .build()

        internal fun validateBaseUrl(
            rawUrl: String,
            allowHttpForTesting: Boolean = false,
        ): Result<HttpUrl> {
            val trimmed = rawUrl.trim()
            if (trimmed.isEmpty()) {
                return Result.failure(IllegalArgumentException("Remote sync endpoint URL is not configured"))
            }
            val normalized = if (trimmed.endsWith("/")) trimmed else "$trimmed/"
            val parsed =
                normalized.toHttpUrlOrNull()
                    ?: return Result.failure(IllegalArgumentException("Invalid remote sync URL: $rawUrl"))
            if (!allowHttpForTesting && !parsed.isHttps) {
                return Result.failure(IllegalArgumentException("Remote sync URL must use HTTPS"))
            }
            if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) {
                return Result.failure(IllegalArgumentException("Remote sync URL cannot contain credentials"))
            }
            if (parsed.query != null || parsed.fragment != null) {
                return Result.failure(IllegalArgumentException("Remote sync URL cannot contain query or fragment"))
            }
            return Result.success(parsed)
        }

        internal fun parseDateVersion(rawText: String): Result<String> {
            val token =
                rawText.lineSequence()
                    .map { it.trim() }
                    .firstOrNull { it.isNotEmpty() }
                    .orEmpty()
            if (token.isEmpty() || !DATE_TOKEN_REGEX.matches(token)) {
                return Result.failure(IllegalArgumentException("Invalid date-update.txt version token"))
            }
            return Result.success(token)
        }

        internal fun isUpdateAvailable(
            localVersion: String,
            remoteVersion: String?,
        ): Boolean {
            val remote = remoteVersion?.trim().orEmpty()
            if (remote.isEmpty()) return false
            val local = localVersion.trim()
            if (local.isEmpty()) return true

            val localDate = parseDateCandidate(local)
            val remoteDate = parseDateCandidate(remote)
            return if (localDate != null && remoteDate != null) {
                remoteDate.isAfter(localDate)
            } else {
                remote != local
            }
        }

        internal fun parseDeviceModelsJson(rawJson: String): Result<List<RemoteDevicePreset>> =
            parsePresetCollection(
                rawJson = rawJson,
                fileName = FILE_DEVICE_MODEL,
                defaultIdForIndex = { "preset_$it" },
                parseObject = ::parseDevicePresetObject,
            )

        internal fun parseAppPropsJson(rawJson: String): Result<List<RemoteAppPropPreset>> =
            parsePresetCollection(
                rawJson = rawJson,
                fileName = FILE_APP_PROPS,
                defaultIdForIndex = { "" },
                parseObject = ::parseAppPropPresetObject,
            )

        private inline fun <T> parsePresetCollection(
            rawJson: String,
            fileName: String,
            defaultIdForIndex: (Int) -> String,
            parseObject: (defaultKey: String, obj: JsonObject) -> T,
        ): Result<List<T>> =
            runCatching {
                when (val root = SYNC_JSON.parseToJsonElement(rawJson.trim())) {
                    is JsonObject -> {
                        require(root.isNotEmpty()) { "$fileName object cannot be empty" }
                        root.entries.map { (key, value) ->
                            val obj =
                                value as? JsonObject
                                    ?: throw IllegalArgumentException("$fileName entry '$key' must be an object")
                            parseObject(key, obj)
                        }
                    }

                    is JsonArray -> {
                        require(root.isNotEmpty()) { "$fileName array cannot be empty" }
                        root.mapIndexed { index, element ->
                            val obj =
                                element as? JsonObject
                                    ?: throw IllegalArgumentException("$fileName element #$index must be an object")
                            parseObject(defaultIdForIndex(index), obj)
                        }
                    }

                    else -> throw IllegalArgumentException("$fileName must be a JSON object or array")
                }
            }

        private fun parseDevicePresetObject(
            id: String,
            obj: JsonObject,
        ): RemoteDevicePreset {
            val propSource = (obj["props"] as? JsonObject) ?: obj
            val props = extractFlatProps(propSource, excludedKeys = setOf("id", "name", "displayName"))
            require(props.isNotEmpty()) { "Device preset '$id' has no properties" }
            val resolvedId = obj.firstNonBlankString("id") ?: id
            val displayName =
                obj.firstNonBlankString("displayName", "name")
                    ?: listOfNotNull(props["MANUFACTURER"], props["MODEL"]).joinToString(" ").ifBlank { resolvedId }
            return RemoteDevicePreset(id = resolvedId, displayName = displayName, props = props)
        }

        private fun parseAppPropPresetObject(
            defaultPackage: String,
            obj: JsonObject,
        ): RemoteAppPropPreset {
            val propSource = (obj["props"] as? JsonObject) ?: obj
            val pkg = (obj.firstNonBlankString("packageName", "package") ?: defaultPackage).trim()
            require(TargetListCodec.isValidPackageName(pkg)) {
                "Invalid package name in app-props.json: '$pkg'"
            }
            val props =
                extractFlatProps(
                    propSource,
                    excludedKeys = setOf("packageName", "package", "presetName", "name"),
                )
            require(props.isNotEmpty()) { "App prop preset '$pkg' has no properties" }
            val presetName = obj.firstNonBlankString("presetName", "name") ?: pkg
            return RemoteAppPropPreset(packageName = pkg, presetName = presetName, props = props)
        }

        private fun JsonObject.firstNonBlankString(vararg keys: String): String? =
            keys.firstNotNullOfOrNull { key ->
                (this[key] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
            }

        private fun extractFlatProps(
            obj: JsonObject,
            excludedKeys: Set<String>,
        ): Map<String, String> {
            val props = linkedMapOf<String, String>()
            for ((key, value) in obj) {
                if (key in excludedKeys) continue
                val primitive =
                    value as? JsonPrimitive
                        ?: throw IllegalArgumentException("Property '$key' must be a JSON primitive")
                props[key] = primitive.content
            }
            return props
        }

        private fun parseDateCandidate(token: String): LocalDate? {
            for (formatter in DATE_FORMATTERS) {
                val parsed = runCatching { LocalDate.parse(token, formatter) }.getOrNull()
                if (parsed != null) return parsed
            }
            return null
        }
    }
}
