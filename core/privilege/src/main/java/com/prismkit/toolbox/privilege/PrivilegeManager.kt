package com.prismkit.toolbox.privilege

import com.prismkit.toolbox.model.PrivilegeMode
import com.prismkit.toolbox.model.PrivilegePreference
import com.prismkit.toolbox.model.PrivilegeStatus
import com.prismkit.toolbox.model.RebootTarget
import com.prismkit.toolbox.model.ShellResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class PrivilegeManager(
    private val rootProvider: PrivilegeProvider,
    private val shizukuProvider: PrivilegeProvider,
    private val standardProvider: PrivilegeProvider,
    private val preferenceProvider: () -> PrivilegePreference = { PrivilegePreference.AUTO },
    private val rootFallbackEnabledProvider: () -> Boolean = { false },
) {
    private val refreshMutex = Mutex()
    private val _status = MutableStateFlow(PrivilegeStatus())
    val status: StateFlow<PrivilegeStatus> = _status.asStateFlow()

    @Volatile
    private var hasRefreshed = false

    suspend fun refreshStatus(): PrivilegeStatus =
        refreshMutex.withLock {
            val standardStatus = standardProvider.detectStatus()
            val shizukuStatus = shizukuProvider.detectStatus()
            val rootStatus = rootProvider.detectStatus()
            val preference = preferenceProvider()
            val rootFallbackEnabled = rootFallbackEnabledProvider()

            val activeMode =
                resolveActiveMode(
                    preference = preference,
                    rootGranted = rootStatus.rootGranted,
                    shizukuAuthorized = shizukuStatus.shizukuAuthorized,
                )

            val combined =
                PrivilegeStatus(
                    activeMode = activeMode,
                    rootGranted = rootStatus.rootGranted,
                    shizukuInstalled = shizukuStatus.shizukuInstalled,
                    shizukuRunning = shizukuStatus.shizukuRunning,
                    shizukuAuthorized = shizukuStatus.shizukuAuthorized,
                    fallbackWriteSettings = standardStatus.fallbackWriteSettings,
                    rootFallbackEnabled = rootFallbackEnabled,
                )
            _status.value = combined
            hasRefreshed = true
            combined
        }

    suspend fun exec(vararg argv: String): ShellResult = activeProvider().exec(*argv)

    suspend fun readFile(path: String): Result<ByteArray> = activeProvider().readFile(path)

    suspend fun writeFileAtomic(
        path: String,
        bytes: ByteArray,
        modeOctal: String = "0644",
    ): Result<Unit> = activeProvider().writeFileAtomic(path, bytes, modeOctal)

    suspend fun grantAppPermission(permission: String): Result<Unit> {
        val current = ensureStatus()
        val provider =
            when {
                current.rootGranted -> rootProvider
                current.shizukuAuthorized -> shizukuProvider
                else -> standardProvider
            }
        val res = provider.grantAppPermission(permission)
        refreshStatus()
        return res
    }

    suspend fun enableRootFallbackPermissions(): Result<Unit> {
        val current = refreshStatus()
        if (!current.rootGranted) {
            return Result.failure(SecurityException("Root access is required to grant fallback permissions"))
        }
        return try {
            val writeSettingsResult = rootProvider.grantAppPermission("android.permission.WRITE_SETTINGS")
            if (writeSettingsResult.isFailure) {
                writeSettingsResult
            } else {
                rootProvider.grantAppPermission("android.permission.WRITE_SECURE_SETTINGS")
            }
        } finally {
            refreshStatus()
        }
    }

    suspend fun reboot(target: RebootTarget): Result<Unit> {
        val current = refreshStatus()
        if (current.activeMode != PrivilegeMode.ROOT || !current.rootGranted) {
            return Result.failure(IllegalStateException("Root access is required to reboot the device"))
        }
        val argv =
            when (target) {
                RebootTarget.SYSTEM -> arrayOf("svc", "power", "reboot")
                RebootTarget.RECOVERY -> arrayOf("svc", "power", "reboot", "recovery")
                RebootTarget.BOOTLOADER -> arrayOf("svc", "power", "reboot", "bootloader")
            }
        val res = rootProvider.exec(*argv)
        return if (res.isSuccess) {
            Result.success(Unit)
        } else {
            Result.failure(
                IllegalStateException(res.stderrText.ifBlank { "Reboot command failed with exit code ${res.exitCode}" }),
            )
        }
    }

    suspend fun requestRootAccess(): PrivilegeStatus {
        (rootProvider as? RootShellProvider)?.requestRootAccess()
        return refreshStatus()
    }

    fun requestShizukuPermission(): Boolean =
        (shizukuProvider as? ShizukuProvider)?.requestPermission() ?: false

    suspend fun sampleShizukuMetrics(surfaceLayerHint: String? = null): Result<RawSystemMetricsSnapshot> {
        val current = ensureStatus()
        if (!current.shizukuAuthorized) {
            return Result.failure(SecurityException("Shizuku is not authorized"))
        }
        val shizuku =
            shizukuProvider as? ShizukuProvider
                ?: return Result.failure(IllegalStateException("Shizuku provider unavailable"))
        return shizuku.sampleSystemMetrics(surfaceLayerHint)
    }

    fun asPrivilegeProvider(): PrivilegeProvider =
        object : PrivilegeProvider {
            override val mode: PrivilegeMode
                get() = status.value.activeMode

            override suspend fun detectStatus(): PrivilegeStatus = refreshStatus()

            override suspend fun exec(vararg argv: String): ShellResult = this@PrivilegeManager.exec(*argv)

            override suspend fun readFile(path: String): Result<ByteArray> = this@PrivilegeManager.readFile(path)

            override suspend fun writeFileAtomic(
                path: String,
                bytes: ByteArray,
                modeOctal: String,
            ): Result<Unit> = this@PrivilegeManager.writeFileAtomic(path, bytes, modeOctal)

            override suspend fun grantAppPermission(permission: String): Result<Unit> =
                this@PrivilegeManager.grantAppPermission(permission)
        }

    private suspend fun ensureStatus(): PrivilegeStatus =
        if (hasRefreshed) _status.value else refreshStatus()

    private suspend fun activeProvider(): PrivilegeProvider =
        when (ensureStatus().activeMode) {
            PrivilegeMode.ROOT -> rootProvider
            PrivilegeMode.SHIZUKU -> shizukuProvider
            PrivilegeMode.STANDARD -> standardProvider
        }

    companion object {
        internal fun resolveActiveMode(
            preference: PrivilegePreference,
            rootGranted: Boolean,
            shizukuAuthorized: Boolean,
        ): PrivilegeMode =
            when (preference) {
                PrivilegePreference.AUTO ->
                    when {
                        rootGranted -> PrivilegeMode.ROOT
                        shizukuAuthorized -> PrivilegeMode.SHIZUKU
                        else -> PrivilegeMode.STANDARD
                    }

                PrivilegePreference.ROOT ->
                    if (rootGranted) PrivilegeMode.ROOT else PrivilegeMode.STANDARD

                PrivilegePreference.SHIZUKU ->
                    if (shizukuAuthorized) PrivilegeMode.SHIZUKU else PrivilegeMode.STANDARD

                PrivilegePreference.STANDARD -> PrivilegeMode.STANDARD
            }
    }
}
