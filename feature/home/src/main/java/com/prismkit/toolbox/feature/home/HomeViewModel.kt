package com.prismkit.toolbox.feature.home

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.prismkit.toolbox.backend.IntegrityBackend
import com.prismkit.toolbox.backend.RemoteDataSyncService
import com.prismkit.toolbox.backend.SpoofBackend
import com.prismkit.toolbox.model.AttestationReport
import com.prismkit.toolbox.model.BackendHealth
import com.prismkit.toolbox.model.KeyboxSummary
import com.prismkit.toolbox.model.PrivilegeMode
import com.prismkit.toolbox.model.PrivilegeStatus
import com.prismkit.toolbox.model.RebootTarget
import com.prismkit.toolbox.model.RemoteSyncStatus
import com.prismkit.toolbox.model.SpoofBackendHealth
import com.prismkit.toolbox.model.SystemDiagnostics
import com.prismkit.toolbox.privilege.PrivilegeManager
import java.io.File
import java.io.FileOutputStream
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class HomeFeedback {
    AVATAR_SAVED,
    AVATAR_SAVE_FAILED,
    AVATAR_REMOVED,
    REBOOT_TRIGGERED,
    REBOOT_REQUIRES_ROOT,
    REBOOT_FAILED,
    DIAGNOSTICS_FAILED,
}

data class HomeUiState(
    val isLoading: Boolean = true,
    val privilegeStatus: PrivilegeStatus = PrivilegeStatus(),
    val diagnostics: SystemDiagnostics? = null,
    val attestation: AttestationReport? = null,
    val backendHealth: BackendHealth? = null,
    val spoofHealth: SpoofBackendHealth? = null,
    val keyboxSummary: KeyboxSummary? = null,
    val targetCount: Int = 0,
    val remoteSyncStatus: RemoteSyncStatus = RemoteSyncStatus(),
    val avatarPath: String? = null,
    val avatarVersion: Long = 0L,
    val actionMessage: HomeFeedback? = null,
    val isRebooting: Boolean = false,
)

class HomeViewModel(
    private val appContext: Context,
    private val privilegeManager: PrivilegeManager,
    private val integrityBackend: IntegrityBackend? = null,
    private val remoteSyncService: RemoteDataSyncService? = null,
    private val spoofBackend: SpoofBackend? = null,
    private val attestationInspector: KeystoreAttestationInspector = KeystoreAttestationInspector(),
    private val diagnosticsCollector: SystemDiagnosticsCollector =
        SystemDiagnosticsCollector(appContext, privilegeManager),
) : ViewModel() {
    private val _uiState = MutableStateFlow(HomeUiState(privilegeStatus = privilegeManager.status.value))
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    private val avatarMutex = Mutex()
    private val diagnosticsMutex = Mutex()
    private var refreshJob: Job? = null
    private var lastObservedMode: PrivilegeMode = privilegeManager.status.value.activeMode

    init {
        loadSavedAvatar()
        if (remoteSyncService != null) {
            viewModelScope.launch {
                remoteSyncService.status.collect { syncStatus ->
                    _uiState.update { it.copy(remoteSyncStatus = syncStatus) }
                }
            }
            viewModelScope.launch {
                try {
                    remoteSyncService.initialize()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // Initial status can remain uninitialized until explicit check/sync.
                }
            }
        }
        viewModelScope.launch {
            privilegeManager.status.drop(1).collect { status ->
                _uiState.update { it.copy(privilegeStatus = status) }
                if (refreshJob?.isActive == true) return@collect
                diagnosticsMutex.withLock {
                    if (status.activeMode != lastObservedMode) {
                        lastObservedMode = status.activeMode
                        try {
                            val refreshedDiagnostics = diagnosticsCollector.collect(status)
                            val refreshedBackend = collectBackendSnapshot()
                            _uiState.update {
                                it.withBackendSnapshot(refreshedBackend).copy(diagnostics = refreshedDiagnostics)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            _uiState.update { it.copy(actionMessage = HomeFeedback.DIAGNOSTICS_FAILED) }
                        }
                    }
                }
            }
        }
        refreshDiagnostics()
    }

    fun refreshDiagnostics() {
        refreshJob?.cancel()
        refreshJob =
            viewModelScope.launch {
                _uiState.update { it.copy(isLoading = true) }
                try {
                    val status = privilegeManager.refreshStatus()
                    diagnosticsMutex.withLock {
                        lastObservedMode = status.activeMode
                        val (diagnostics, attestation, backendSnapshot) =
                            coroutineScope {
                                val diagDeferred = async { diagnosticsCollector.collect(status) }
                                val attestDeferred = async { attestationInspector.inspect(appContext) }
                                val backendDeferred = async { collectBackendSnapshot() }
                                Triple(diagDeferred.await(), attestDeferred.await(), backendDeferred.await())
                            }
                        _uiState.update {
                            it.withBackendSnapshot(backendSnapshot).copy(
                                privilegeStatus = status,
                                diagnostics = diagnostics,
                                attestation = attestation,
                            )
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    _uiState.update { it.copy(actionMessage = HomeFeedback.DIAGNOSTICS_FAILED) }
                } finally {
                    _uiState.update { it.copy(isLoading = false) }
                }
            }
    }

    private data class BackendSnapshot(
        val health: BackendHealth?,
        val spoofHealth: SpoofBackendHealth?,
        val keyboxSummary: KeyboxSummary?,
        val targetCount: Int,
    )

    private fun HomeUiState.withBackendSnapshot(snapshot: BackendSnapshot): HomeUiState =
        copy(
            backendHealth = snapshot.health,
            spoofHealth = snapshot.spoofHealth,
            keyboxSummary = snapshot.keyboxSummary,
            targetCount = snapshot.targetCount,
        )

    private suspend inline fun <T> probeSafely(crossinline probe: suspend () -> T): T? =
        try {
            probe()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }

    private suspend fun collectBackendSnapshot(): BackendSnapshot {
        val spoofHealth = spoofBackend?.let { backend -> probeSafely { backend.probeHealth() } }
        val backend = integrityBackend ?: return BackendSnapshot(null, spoofHealth, null, 0)
        val health = probeSafely { backend.probeHealth() }
        val keyboxSummary =
            if (health?.writable == true) {
                backend.readKeyboxSummary().getOrNull()
            } else {
                null
            }
        val targetCount =
            if (health?.writable == true) {
                backend.readTargets().getOrNull()?.size ?: 0
            } else {
                0
            }
        return BackendSnapshot(
            health = health,
            spoofHealth = spoofHealth,
            keyboxSummary = keyboxSummary,
            targetCount = targetCount,
        )
    }

    fun saveAvatarFromUri(uri: Uri) {
        viewModelScope.launch {
            val saved =
                avatarMutex.withLock {
                    withContext(Dispatchers.IO) { persistResizedAvatar(uri) }
                }
            if (saved != null) {
                val (savedPath, lastModified) = saved
                _uiState.update {
                    it.copy(
                        avatarPath = savedPath,
                        avatarVersion = maxOf(it.avatarVersion + 1L, lastModified),
                        actionMessage = HomeFeedback.AVATAR_SAVED,
                    )
                }
            } else {
                _uiState.update { it.copy(actionMessage = HomeFeedback.AVATAR_SAVE_FAILED) }
            }
        }
    }

    private fun persistResizedAvatar(uri: Uri): Pair<String, Long>? =
        runCatching {
            val resolver = appContext.contentResolver
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { input ->
                BitmapFactory.decodeStream(input, null, boundsOpts)
            }
            if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return@runCatching null

            var sampleSize = 1
            val maxDim = max(boundsOpts.outWidth, boundsOpts.outHeight)
            while (maxDim / sampleSize > MAX_AVATAR_DIMENSION_PX) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val bitmap =
                resolver.openInputStream(uri)?.use { input ->
                    BitmapFactory.decodeStream(input, null, decodeOpts)
                } ?: return@runCatching null

            val targetFile = File(appContext.filesDir, AVATAR_FILENAME)
            val tmpFile = File(appContext.filesDir, "$AVATAR_FILENAME.tmp")
            try {
                FileOutputStream(tmpFile).use { out ->
                    check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)) {
                        "Bitmap JPEG compression failed"
                    }
                    out.flush()
                }
                if (!tmpFile.renameTo(targetFile)) {
                    tmpFile.copyTo(targetFile, overwrite = true)
                    tmpFile.delete()
                }
                targetFile.absolutePath to targetFile.lastModified()
            } finally {
                bitmap.recycle()
                if (tmpFile.exists()) tmpFile.delete()
            }
        }.getOrNull()

    fun removeAvatar() {
        viewModelScope.launch {
            avatarMutex.withLock {
                withContext(Dispatchers.IO) {
                    runCatching {
                        val avatarFile = File(appContext.filesDir, AVATAR_FILENAME)
                        if (avatarFile.exists()) avatarFile.delete()
                    }
                }
                _uiState.update {
                    it.copy(
                        avatarPath = null,
                        avatarVersion = it.avatarVersion + 1L,
                        actionMessage = HomeFeedback.AVATAR_REMOVED,
                    )
                }
            }
        }
    }

    fun reboot(target: RebootTarget) {
        if (_uiState.value.isRebooting) return
        viewModelScope.launch {
            _uiState.update { it.copy(isRebooting = true) }
            try {
                val result = privilegeManager.reboot(target)
                val feedback =
                    when {
                        result.isSuccess -> HomeFeedback.REBOOT_TRIGGERED
                        privilegeManager.status.value.activeMode != PrivilegeMode.ROOT ||
                            !privilegeManager.status.value.rootGranted -> HomeFeedback.REBOOT_REQUIRES_ROOT
                        else -> HomeFeedback.REBOOT_FAILED
                    }
                _uiState.update { it.copy(actionMessage = feedback) }
            } finally {
                _uiState.update { it.copy(isRebooting = false) }
            }
        }
    }

    fun consumeActionMessage() {
        _uiState.update { it.copy(actionMessage = null) }
    }

    private fun loadSavedAvatar() {
        viewModelScope.launch {
            avatarMutex.withLock {
                val existing =
                    withContext(Dispatchers.IO) {
                        val file = File(appContext.filesDir, AVATAR_FILENAME)
                        if (file.exists() && file.length() > 0L) {
                            file.absolutePath to maxOf(1L, file.lastModified())
                        } else {
                            null
                        }
                    }
                _uiState.update { state ->
                    if (existing != null) {
                        state.copy(avatarPath = existing.first, avatarVersion = existing.second)
                    } else {
                        state.copy(avatarPath = null)
                    }
                }
            }
        }
    }

    companion object {
        private const val AVATAR_FILENAME = "avatar.jpg"
        private const val MAX_AVATAR_DIMENSION_PX = 512
    }
}

class HomeViewModelFactory(
    private val appContext: Context,
    private val privilegeManager: PrivilegeManager,
    private val integrityBackend: IntegrityBackend? = null,
    private val remoteSyncService: RemoteDataSyncService? = null,
    private val spoofBackend: SpoofBackend? = null,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(HomeViewModel::class.java)) {
            return HomeViewModel(
                appContext = appContext.applicationContext,
                privilegeManager = privilegeManager,
                integrityBackend = integrityBackend,
                remoteSyncService = remoteSyncService,
                spoofBackend = spoofBackend,
            ) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
    }
}
