package com.prismkit.toolbox.feature.integrity

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.prismkit.toolbox.backend.BackupArtifact
import com.prismkit.toolbox.backend.IntegrityBackend
import com.prismkit.toolbox.backend.IntegrityBundleCodec
import com.prismkit.toolbox.backend.KeyboxXmlValidator
import com.prismkit.toolbox.backend.PifProfileCodec
import com.prismkit.toolbox.backend.RemoteDataSyncService
import com.prismkit.toolbox.backend.SecurityPatchValidator
import com.prismkit.toolbox.backend.TargetListCodec
import com.prismkit.toolbox.model.BackendHealth
import com.prismkit.toolbox.model.IntegrityBundle
import com.prismkit.toolbox.model.IntegrityFlags
import com.prismkit.toolbox.model.KeyboxSummary
import com.prismkit.toolbox.model.PifProfile
import com.prismkit.toolbox.model.RemoteSyncConfig
import com.prismkit.toolbox.model.RemoteSyncStatus
import com.prismkit.toolbox.model.SecurityPatchConfig
import com.prismkit.toolbox.model.SecurityPatchSource
import com.prismkit.toolbox.model.TargetEntry
import com.prismkit.toolbox.model.TargetMode
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.Clock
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

data class InstalledAppInfo(
    val packageName: String,
    val label: String,
    val isSystemApp: Boolean,
)

enum class IntegrityFeedback {
    REFRESHED,
    PIF_SAVED,
    KEYBOX_SAVED,
    KEYBOX_IMPORTED,
    PATCH_SAVED,
    TARGETS_SAVED,
    FLAGS_SAVED,
    BACKUP_RESTORED,
    NO_BACKUP_FOUND,
    BUNDLE_EXPORTED,
    BUNDLE_IMPORTED,
    REMOTE_CONFIG_SAVED,
    REMOTE_UP_TO_DATE,
    REMOTE_UPDATE_FOUND,
    REMOTE_SYNCED,
    ERROR,
}

/**
 * UI state for Integrity Fix & Target List screens.
 * Intentionally omits raw `keyboxXml` so private keys never remain in long-lived UI state.
 */
data class IntegrityUiState(
    val isLoading: Boolean = true,
    val isBusy: Boolean = false,
    val isLoadingApps: Boolean = false,
    val health: BackendHealth = BackendHealth(),
    val pifProfile: PifProfile? = null,
    val keyboxSummary: KeyboxSummary = KeyboxSummary(),
    val targets: List<TargetEntry> = emptyList(),
    val securityPatch: SecurityPatchConfig = SecurityPatchConfig(),
    val flags: IntegrityFlags = IntegrityFlags(),
    val installedApps: List<InstalledAppInfo> = emptyList(),
    val remoteSyncConfig: RemoteSyncConfig = RemoteSyncConfig(),
    val remoteSyncStatus: RemoteSyncStatus = RemoteSyncStatus(),
    val feedback: IntegrityFeedback? = null,
    val feedbackDetail: String? = null,
)

class IntegrityFixViewModel(
    private val appContext: Context? = null,
    private val backend: IntegrityBackend,
    private val remoteSyncService: RemoteDataSyncService,
    private val installedAppsLoader: suspend () -> List<InstalledAppInfo> = {
        loadInstalledPackages(appContext)
    },
    private val inputStreamOpener: (Uri) -> InputStream? = { uri ->
        appContext?.contentResolver?.openInputStream(uri)
    },
    private val outputStreamOpener: (Uri) -> OutputStream? = { uri ->
        appContext?.contentResolver?.openOutputStream(uri)
    },
    private val clock: Clock = Clock.systemDefaultZone(),
) : ViewModel() {
    private val _uiState = MutableStateFlow(IntegrityUiState())
    val uiState: StateFlow<IntegrityUiState> = _uiState.asStateFlow()

    private val backendMutex = Mutex()
    private val appsMutex = Mutex()
    private var appsLoaded = false

    init {
        viewModelScope.launch {
            remoteSyncService.config.collect { cfg ->
                _uiState.update { it.copy(remoteSyncConfig = cfg) }
            }
        }
        viewModelScope.launch {
            remoteSyncService.status.collect { status ->
                _uiState.update { it.copy(remoteSyncStatus = status) }
            }
        }
        viewModelScope.launch {
            try {
                remoteSyncService.initialize()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Non-fatal cache probe error; surface on explicit sync/check.
            }
            refreshInternal(emitFeedback = false)
        }
    }

    fun refresh(showFeedback: Boolean = false) {
        viewModelScope.launch {
            refreshInternal(emitFeedback = showFeedback)
        }
    }

    fun updateFlag(transform: (IntegrityFlags) -> IntegrityFlags) {
        viewModelScope.launch {
            runMutation(IntegrityFeedback.FLAGS_SAVED) {
                val updated = transform(_uiState.value.flags)
                backend.writeIntegrityFlags(updated).getOrThrow()
            }
        }
    }

    fun savePifProfile(profile: PifProfile) {
        viewModelScope.launch {
            runMutation(IntegrityFeedback.PIF_SAVED) {
                backend.writePifProfile(profile).getOrThrow()
            }
        }
    }

    fun savePifFromRawJson(rawJson: String) {
        viewModelScope.launch {
            runMutation(IntegrityFeedback.PIF_SAVED) {
                val parsed = PifProfileCodec.parseJson(rawJson).getOrThrow()
                backend.writePifProfile(parsed).getOrThrow()
            }
        }
    }

    fun loadRawKeyboxForEditor(onResult: (String) -> Unit) {
        viewModelScope.launch {
            val xml =
                backendMutex.withLock {
                    backend.readKeyboxXml().getOrElse { err ->
                        emitError(err)
                        null
                    }
                } ?: ""
            onResult(xml)
        }
    }

    fun saveKeyboxXml(rawXml: String) {
        viewModelScope.launch {
            runMutation(IntegrityFeedback.KEYBOX_SAVED) {
                backend.writeKeyboxXml(rawXml).getOrThrow()
            }
        }
    }

    fun importKeyboxFromUri(uri: Uri) {
        importFromUri(
            uri = uri,
            maxBytes = KeyboxXmlValidator.MAX_KEYBOX_BYTES,
            openErrorMessage = "Unable to open selected Keybox XML file",
            onBytes = ::importKeyboxBytes,
        )
    }

    suspend fun importKeyboxBytes(bytes: ByteArray): Result<Unit> {
        if (bytes.size > KeyboxXmlValidator.MAX_KEYBOX_BYTES) {
            val err = IllegalArgumentException("Keybox XML exceeds ${KeyboxXmlValidator.MAX_KEYBOX_BYTES} bytes")
            emitError(err)
            return Result.failure(err)
        }
        return runMutation(IntegrityFeedback.KEYBOX_IMPORTED) {
            backend.writeKeyboxXml(bytes.toString(Charsets.UTF_8)).getOrThrow()
        }
    }

    fun saveSecurityPatch(config: SecurityPatchConfig) {
        viewModelScope.launch {
            runMutation(IntegrityFeedback.PATCH_SAVED) {
                backend.writeSecurityPatch(config).getOrThrow()
            }
        }
    }

    fun applySecurityPatchToday() {
        viewModelScope.launch {
            runMutation(IntegrityFeedback.PATCH_SAVED) {
                val today = SecurityPatchValidator.todayYyyyMmDd(clock)
                val updated =
                    _uiState.value.securityPatch.copy(
                        all = today,
                        source = SecurityPatchSource.TODAY,
                    )
                backend.writeSecurityPatch(updated).getOrThrow()
            }
        }
    }

    fun applySecurityPatchFromPif() {
        viewModelScope.launch {
            runMutation(IntegrityFeedback.PATCH_SAVED) {
                val pif = _uiState.value.pifProfile ?: backend.readPifProfile().getOrNull()
                val rawPatch =
                    pif?.securityPatch?.takeIf { it.isNotBlank() }
                        ?: throw IllegalStateException("Active PIF profile has no SECURITY_PATCH field")
                val normalized = SecurityPatchValidator.normalizeFromPif(rawPatch).getOrThrow()
                val updated =
                    _uiState.value.securityPatch.copy(
                        all = normalized,
                        source = SecurityPatchSource.FROM_PIF,
                    )
                backend.writeSecurityPatch(updated).getOrThrow()
            }
        }
    }

    fun loadInstalledAppsIfNeeded(forceReload: Boolean = false) {
        viewModelScope.launch {
            appsMutex.withLock {
                if (appsLoaded && !forceReload) return@withLock
                _uiState.update { it.copy(isLoadingApps = true) }
                try {
                    val apps = withContext(Dispatchers.IO) { installedAppsLoader() }
                    appsLoaded = true
                    _uiState.update { it.copy(installedApps = apps) }
                } catch (e: CancellationException) {
                    throw e
                } catch (err: Throwable) {
                    emitError(err)
                } finally {
                    _uiState.update { it.copy(isLoadingApps = false) }
                }
            }
        }
    }

    fun setTargetEnabled(
        packageName: String,
        enabled: Boolean,
        mode: TargetMode = TargetMode.AUTO,
    ) {
        viewModelScope.launch {
            runMutation(IntegrityFeedback.TARGETS_SAVED) {
                val trimmed = packageName.trim()
                val current = _uiState.value.targets.toMutableList()
                val index = current.indexOfFirst { it.packageName == trimmed }
                if (enabled) {
                    if (index >= 0) {
                        current[index] = current[index].copy(mode = mode)
                    } else {
                        current += TargetEntry(packageName = trimmed, mode = mode)
                    }
                } else if (index >= 0) {
                    current.removeAt(index)
                }
                backend.writeTargets(current).getOrThrow()
            }
        }
    }

    fun setTargetMode(
        packageName: String,
        mode: TargetMode,
    ) {
        setTargetEnabled(packageName = packageName, enabled = true, mode = mode)
    }

    fun addManualTarget(
        packageName: String,
        mode: TargetMode = TargetMode.AUTO,
    ) {
        val trimmed = packageName.trim()
        if (!TargetListCodec.isValidPackageName(trimmed)) {
            emitError(IllegalArgumentException("Invalid package name: $packageName"))
            return
        }
        setTargetEnabled(packageName = trimmed, enabled = true, mode = mode)
    }

    fun removeTarget(packageName: String) {
        setTargetEnabled(packageName = packageName, enabled = false)
    }

    fun restoreBackup(artifact: BackupArtifact) {
        viewModelScope.launch {
            runMutation(IntegrityFeedback.BACKUP_RESTORED) {
                backend.restoreBackup(artifact).getOrThrow()
            }
        }
    }

    fun restoreAllBackups() {
        viewModelScope.launch {
            runMutationDynamic {
                val count = backend.restoreAllBackups().getOrThrow()
                if (count > 0) IntegrityFeedback.BACKUP_RESTORED else IntegrityFeedback.NO_BACKUP_FOUND
            }
        }
    }

    fun exportBundleToUri(
        uri: Uri,
        includeKeybox: Boolean,
    ) {
        viewModelScope.launch {
            val bytes = exportBundleBytes(includeKeybox).getOrElse { return@launch }
            val writeResult =
                withContext(Dispatchers.IO) {
                    runCatching {
                        val out =
                            outputStreamOpener(uri)
                                ?: throw IOException("Unable to open destination file for export")
                        out.use { stream ->
                            stream.write(bytes)
                            stream.flush()
                        }
                    }
                }
            writeResult.fold(
                onSuccess = {
                    _uiState.update {
                        it.copy(feedback = IntegrityFeedback.BUNDLE_EXPORTED, feedbackDetail = null)
                    }
                },
                onFailure = { err ->
                    if (err is CancellationException) throw err
                    emitError(err)
                },
            )
        }
    }

    suspend fun exportBundleBytes(includeKeybox: Boolean): Result<ByteArray> =
        backendMutex.withLock {
            _uiState.update { it.copy(isBusy = true) }
            try {
                val health = backend.probeHealth()
                if (!health.writable) {
                    throw SecurityException(
                        health.diagnosticsMessage ?: "Root access is required to export Integrity bundle",
                    )
                }
                val pif = backend.readPifProfile().getOrThrow()
                val targets = backend.readTargets().getOrThrow()
                val patch = backend.readSecurityPatch().getOrThrow()
                val flags = backend.readIntegrityFlags().getOrThrow()
                val keyboxXml = if (includeKeybox) backend.readKeyboxXml().getOrThrow() else null
                val bundle =
                    IntegrityBundle(
                        schemaVersion = IntegrityBundle.CURRENT_SCHEMA_VERSION,
                        exportedAtEpochMs = clock.millis(),
                        pifProfile = pif,
                        targets = targets,
                        securityPatch = patch,
                        integrityFlags = flags,
                        keyboxXml = keyboxXml,
                    )
                val encoded = IntegrityBundleCodec.encode(bundle, includeKeybox = includeKeybox)
                Result.success(encoded.toByteArray(Charsets.UTF_8))
            } catch (e: CancellationException) {
                throw e
            } catch (err: Throwable) {
                emitError(err)
                Result.failure(err)
            } finally {
                _uiState.update { it.copy(isBusy = false) }
            }
        }

    fun importBundleFromUri(uri: Uri) {
        importFromUri(
            uri = uri,
            maxBytes = IntegrityBundleCodec.MAX_BUNDLE_BYTES,
            openErrorMessage = "Unable to open selected bundle file",
            onBytes = ::importBundleBytes,
        )
    }

    suspend fun importBundleBytes(bytes: ByteArray): Result<Unit> =
        runMutation(IntegrityFeedback.BUNDLE_IMPORTED) {
            val bundle = IntegrityBundleCodec.decodeAndValidate(bytes.toString(Charsets.UTF_8)).getOrThrow()
            bundle.pifProfile?.let { backend.writePifProfile(it).getOrThrow() }
            backend.writeTargets(bundle.targets).getOrThrow()
            bundle.securityPatch?.let { backend.writeSecurityPatch(it).getOrThrow() }
            bundle.integrityFlags?.let { backend.writeIntegrityFlags(it).getOrThrow() }
            bundle.keyboxXml?.let { backend.writeKeyboxXml(it).getOrThrow() }
        }

    fun updateRemoteSyncConfig(transform: (RemoteSyncConfig) -> RemoteSyncConfig) {
        runBusyAction {
            remoteSyncService.updateConfig(transform).getOrThrow()
            IntegrityFeedback.REMOTE_CONFIG_SAVED
        }
    }

    fun checkRemoteUpdates() {
        runBusyAction {
            val status = remoteSyncService.checkForUpdates().getOrThrow()
            if (status.updateAvailable) {
                IntegrityFeedback.REMOTE_UPDATE_FOUND
            } else {
                IntegrityFeedback.REMOTE_UP_TO_DATE
            }
        }
    }

    fun syncRemoteNow() {
        viewModelScope.launch {
            runMutation(IntegrityFeedback.REMOTE_SYNCED) {
                remoteSyncService.syncNow(applyToBackend = backend).getOrThrow()
            }
        }
    }

    fun consumeFeedback() {
        _uiState.update { it.copy(feedback = null, feedbackDetail = null) }
    }

    private fun importFromUri(
        uri: Uri,
        maxBytes: Int,
        openErrorMessage: String,
        onBytes: suspend (ByteArray) -> Result<Unit>,
    ) {
        viewModelScope.launch {
            val bytesResult =
                withContext(Dispatchers.IO) {
                    runCatching {
                        val stream = inputStreamOpener(uri) ?: throw IOException(openErrorMessage)
                        stream.use { readBoundedBytes(it, maxBytes) }
                    }
                }
            val bytes =
                bytesResult.getOrElse { err ->
                    if (err is CancellationException) throw err
                    emitError(err)
                    return@launch
                }
            onBytes(bytes)
        }
    }

    private fun runBusyAction(block: suspend () -> IntegrityFeedback) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            try {
                val feedback = block()
                _uiState.update { it.copy(feedback = feedback, feedbackDetail = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (err: Throwable) {
                emitError(err)
            } finally {
                _uiState.update { it.copy(isBusy = false) }
            }
        }
    }

    private suspend fun runMutation(
        successFeedback: IntegrityFeedback,
        block: suspend () -> Unit,
    ): Result<Unit> =
        runMutationDynamic {
            block()
            successFeedback
        }

    private suspend fun runMutationDynamic(
        block: suspend () -> IntegrityFeedback,
    ): Result<Unit> =
        backendMutex.withLock {
            _uiState.update { it.copy(isBusy = true) }
            try {
                val feedback = block()
                refreshStateOnlyLocked()
                _uiState.update { it.copy(feedback = feedback, feedbackDetail = null) }
                Result.success(Unit)
            } catch (e: CancellationException) {
                throw e
            } catch (err: Throwable) {
                emitError(err)
                Result.failure(err)
            } finally {
                _uiState.update { it.copy(isBusy = false) }
            }
        }

    private suspend fun refreshInternal(emitFeedback: Boolean) {
        backendMutex.withLock {
            _uiState.update { it.copy(isLoading = true) }
            try {
                refreshStateOnlyLocked()
                if (emitFeedback) {
                    _uiState.update { it.copy(feedback = IntegrityFeedback.REFRESHED, feedbackDetail = null) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (err: Throwable) {
                emitError(err)
            } finally {
                _uiState.update { it.copy(isLoading = false) }
            }
        }
    }

    private suspend fun refreshStateOnlyLocked() {
        val health = backend.probeHealth()
        val pif = backend.readPifProfile().getOrNull()
        val keyboxSummary = backend.readKeyboxSummary().getOrDefault(KeyboxSummary())
        val targets = backend.readTargets().getOrDefault(emptyList())
        val patch = backend.readSecurityPatch().getOrDefault(SecurityPatchConfig())
        val flags = backend.readIntegrityFlags().getOrDefault(IntegrityFlags())

        _uiState.update {
            it.copy(
                health = health,
                pifProfile = pif,
                keyboxSummary = keyboxSummary,
                targets = targets,
                securityPatch = patch,
                flags = flags,
            )
        }
    }

    private fun emitError(err: Throwable) {
        _uiState.update {
            it.copy(
                feedback = IntegrityFeedback.ERROR,
                feedbackDetail = err.message?.ifBlank { "Unexpected error" } ?: "Unexpected error",
            )
        }
    }

    private fun readBoundedBytes(
        stream: InputStream,
        maxBytes: Int,
    ): ByteArray {
        val buffer = ByteArray(8192)
        val out = ByteArrayOutputStream()
        var total = 0
        while (true) {
            val read = stream.read(buffer)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
                throw IllegalArgumentException("Selected file exceeds $maxBytes byte limit")
            }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    companion object {
        private fun loadInstalledPackages(context: Context?): List<InstalledAppInfo> {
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
                    InstalledAppInfo(
                        packageName = info.packageName,
                        label = label.ifBlank { info.packageName },
                        isSystemApp = isSystem,
                    )
                }.sortedBy { it.label.lowercase(Locale.ROOT) }
        }
    }
}

class IntegrityFixViewModelFactory(
    private val appContext: Context,
    private val backend: IntegrityBackend,
    private val remoteSyncService: RemoteDataSyncService,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(IntegrityFixViewModel::class.java)) {
            return IntegrityFixViewModel(
                appContext = appContext.applicationContext,
                backend = backend,
                remoteSyncService = remoteSyncService,
            ) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
    }
}
