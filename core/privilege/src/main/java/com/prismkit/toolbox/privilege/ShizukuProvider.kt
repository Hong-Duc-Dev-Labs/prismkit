package com.prismkit.toolbox.privilege

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.RemoteException
import android.system.Os
import android.system.OsConstants
import androidx.annotation.Keep
import com.prismkit.toolbox.model.PrivilegeMode
import com.prismkit.toolbox.model.PrivilegeStatus
import com.prismkit.toolbox.model.ShellResult
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume
import kotlin.system.exitProcess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

@Keep
class PrismShizukuUserService : IPrismShizukuService.Stub() {
    override fun destroy() {
        exitProcess(0)
    }

    override fun execCommand(argv: Array<out String>?): Bundle {
        val result =
            if (argv == null || argv.isEmpty()) {
                ShellResult(exitCode = -1, stderr = listOf("Empty command"))
            } else {
                runBoundedProcess(argv, timeoutSeconds = 10L)
            }
        return Bundle().apply {
            putInt(KEY_EXIT_CODE, result.exitCode)
            putStringArrayList(KEY_STDOUT, ArrayList(result.stdout))
            putStringArrayList(KEY_STDERR, ArrayList(result.stderr))
        }
    }

    override fun readFile(path: String?): Bundle {
        val validPath =
            PrivilegePathValidator.validateReadPath(path.orEmpty()).getOrElse { err ->
                return failureBundle(err.message ?: "Invalid read path")
            }
        return try {
            val target = File(validPath)
            val canonical = target.canonicalPath
            if (!PrivilegePathValidator.isCanonicalPathAllowed(canonical, PrivilegePathValidator.ALLOWED_READ_PREFIXES)) {
                return failureBundle("Canonical path escapes allowed read prefixes: $canonical")
            }
            val bytes =
                target.inputStream().use { input ->
                    readBoundedBytes(input, MAX_BINDER_TRANSFER_BYTES)
                }
            Bundle().apply {
                putBoolean(KEY_OK, true)
                putByteArray(KEY_BYTES, bytes)
            }
        } catch (t: Throwable) {
            failureBundle(t.message ?: "Unable to read $validPath via Shizuku")
        }
    }

    override fun writeFileAtomic(
        path: String?,
        content: ByteArray?,
        modeOctal: String?,
    ): Bundle {
        if (content == null) return failureBundle("Null content")
        if (content.size > MAX_BINDER_TRANSFER_BYTES) {
            return failureBundle("Payload exceeds ${MAX_BINDER_TRANSFER_BYTES} byte Shizuku Binder limit")
        }
        val validPath =
            PrivilegePathValidator.validateWritePath(path.orEmpty()).getOrElse { err ->
                return failureBundle(err.message ?: "Invalid write path")
            }
        val validMode =
            PrivilegePathValidator.validateOctalMode(modeOctal.orEmpty()).getOrElse { err ->
                return failureBundle(err.message ?: "Invalid file mode")
            }

        val target = File(validPath)
        val tmp = File("$validPath.prismkit.${UUID.randomUUID()}.tmp")
        var streamOpened = false
        var fd: java.io.FileDescriptor? = null
        return try {
            if (Files.isSymbolicLink(target.toPath())) {
                return failureBundle("Refusing to write to symlink target: $validPath")
            }
            val parent = target.parentFile ?: return failureBundle("Missing parent directory")
            parent.mkdirs()
            val canonicalParent = parent.canonicalPath
            if (!PrivilegePathValidator.isCanonicalPathAllowed(canonicalParent, PrivilegePathValidator.ALLOWED_WRITE_PREFIXES)) {
                return failureBundle("Canonical parent escapes allowed write prefixes: $canonicalParent")
            }

            val modeInt = validMode.toInt(8)
            fd =
                Os.open(
                    tmp.absolutePath,
                    OsConstants.O_WRONLY or OsConstants.O_CREAT or OsConstants.O_EXCL,
                    modeInt,
                )
            FileOutputStream(fd).use { out ->
                streamOpened = true
                out.write(content)
                out.fd.sync()
            }
            Os.chmod(tmp.absolutePath, modeInt)
            Os.rename(tmp.absolutePath, target.absolutePath)
            Bundle().apply { putBoolean(KEY_OK, true) }
        } catch (t: Throwable) {
            if (fd != null && !streamOpened) {
                runCatching { Os.close(fd) }
            }
            tmp.delete()
            failureBundle(t.message ?: "Shizuku atomic write failed")
        }
    }

    private fun failureBundle(message: String): Bundle =
        Bundle().apply {
            putBoolean(KEY_OK, false)
            putString(KEY_ERROR, message)
        }

    companion object {
        const val KEY_EXIT_CODE = "exit_code"
        const val KEY_STDOUT = "stdout"
        const val KEY_STDERR = "stderr"
        const val KEY_OK = "ok"
        const val KEY_BYTES = "bytes"
        const val KEY_ERROR = "error"
        const val MAX_BINDER_TRANSFER_BYTES = 512 * 1024
    }
}

class ShizukuProvider(
    private val context: Context,
) : PrivilegeProvider {
    override val mode: PrivilegeMode = PrivilegeMode.SHIZUKU

    private val serviceMutex = Mutex()
    private val binderLock = Any()
    private val _statusChangeTick = MutableStateFlow(0L)
    val statusChangeTick: StateFlow<Long> = _statusChangeTick.asStateFlow()

    private var remoteBinder: IBinder? = null
    private var remoteService: IPrismShizukuService? = null
    private var serviceConnection: ServiceConnection? = null

    private val binderReceivedListener =
        Shizuku.OnBinderReceivedListener {
            _statusChangeTick.update { it + 1 }
        }

    private val binderDeadListener =
        Shizuku.OnBinderDeadListener {
            clearCachedService()
            _statusChangeTick.update { it + 1 }
        }

    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, _ ->
            if (requestCode == REQUEST_CODE_SHIZUKU) {
                _statusChangeTick.update { it + 1 }
            }
        }

    init {
        runCatching {
            Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
            Shizuku.addRequestPermissionResultListener(permissionResultListener)
        }
    }

    override suspend fun detectStatus(): PrivilegeStatus =
        withContext(Dispatchers.IO) {
            val installed = isShizukuInstalled()
            val running = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
            val authorized = running && hasShizukuPermission()
            PrivilegeStatus(
                activeMode = if (authorized) PrivilegeMode.SHIZUKU else PrivilegeMode.STANDARD,
                shizukuInstalled = installed,
                shizukuRunning = running,
                shizukuAuthorized = authorized,
            )
        }

    fun requestPermission(): Boolean =
        runCatching {
            if (!Shizuku.pingBinder() || Shizuku.isPreV11()) {
                false
            } else {
                Shizuku.requestPermission(REQUEST_CODE_SHIZUKU)
                true
            }
        }.getOrDefault(false)

    override suspend fun exec(vararg argv: String): ShellResult =
        withContext(Dispatchers.IO) {
            if (argv.isEmpty()) {
                return@withContext ShellResult(exitCode = -1, stderr = listOf("Empty command"))
            }
            callServiceWithRetry { service ->
                val bundle = service.execCommand(argv)
                ShellResult(
                    exitCode = bundle.getInt(PrismShizukuUserService.KEY_EXIT_CODE, -1),
                    stdout = bundle.getStringArrayList(PrismShizukuUserService.KEY_STDOUT).orEmpty(),
                    stderr = bundle.getStringArrayList(PrismShizukuUserService.KEY_STDERR).orEmpty(),
                )
            }.getOrElse { err ->
                ShellResult(
                    exitCode = -1,
                    stderr = listOf(err.message ?: "Shizuku exec failed"),
                )
            }
        }

    override suspend fun readFile(path: String): Result<ByteArray> =
        withContext(Dispatchers.IO) {
            val validPath = PrivilegePathValidator.validateReadPath(path).getOrElse { return@withContext Result.failure(it) }
            callServiceWithRetry { service ->
                val bundle = service.readFile(validPath)
                if (!bundle.getBoolean(PrismShizukuUserService.KEY_OK, false)) {
                    throw IOException(bundle.getString(PrismShizukuUserService.KEY_ERROR) ?: "Shizuku read failed")
                }
                bundle.getByteArray(PrismShizukuUserService.KEY_BYTES)
                    ?: throw IOException("Missing bytes payload in Shizuku read response")
            }
        }

    override suspend fun writeFileAtomic(
        path: String,
        bytes: ByteArray,
        modeOctal: String,
    ): Result<Unit> =
        withContext(Dispatchers.IO) {
            val validPath = PrivilegePathValidator.validateWritePath(path).getOrElse { return@withContext Result.failure(it) }
            val validMode = PrivilegePathValidator.validateOctalMode(modeOctal).getOrElse { return@withContext Result.failure(it) }
            if (bytes.size > PrismShizukuUserService.MAX_BINDER_TRANSFER_BYTES) {
                return@withContext Result.failure(
                    IllegalArgumentException(
                        "Payload exceeds ${PrismShizukuUserService.MAX_BINDER_TRANSFER_BYTES} byte Shizuku Binder limit",
                    ),
                )
            }

            callServiceWithRetry { service ->
                val bundle = service.writeFileAtomic(validPath, bytes, validMode)
                if (!bundle.getBoolean(PrismShizukuUserService.KEY_OK, false)) {
                    throw IOException(bundle.getString(PrismShizukuUserService.KEY_ERROR) ?: "Shizuku write failed")
                }
            }
        }

    override suspend fun grantAppPermission(permission: String): Result<Unit> {
        val argv = buildPermissionGrantArgv(context.packageName, permission).getOrElse { return Result.failure(it) }
        if (!isAuthorizedNow()) {
            return Result.failure(SecurityException("Shizuku is not authorized"))
        }
        val result = exec(*argv.toTypedArray())
        return if (result.isSuccess) {
            Result.success(Unit)
        } else {
            Result.failure(IOException(result.stderrText.ifBlank { "Shizuku failed to grant $permission" }))
        }
    }

    fun close() {
        runCatching {
            Shizuku.removeBinderReceivedListener(binderReceivedListener)
            Shizuku.removeBinderDeadListener(binderDeadListener)
            Shizuku.removeRequestPermissionResultListener(permissionResultListener)
        }
        val conn: ServiceConnection?
        synchronized(binderLock) {
            conn = serviceConnection
            serviceConnection = null
            remoteBinder = null
            remoteService = null
        }
        if (conn != null) {
            unbindQuietly(conn)
        }
    }

    private suspend fun <T> callServiceWithRetry(block: (IPrismShizukuService) -> T): Result<T> {
        if (!isAuthorizedNow()) {
            return Result.failure(SecurityException("Shizuku is not authorized"))
        }
        for (attempt in 0 until 2) {
            val service =
                getUserService()
                    ?: return Result.failure(IllegalStateException("Failed to bind Shizuku UserService"))
            try {
                return Result.success(block(service))
            } catch (e: CancellationException) {
                throw e
            } catch (e: RemoteException) {
                clearCachedService(expectedService = service)
                if (attempt == 1) return Result.failure(e)
            } catch (t: Throwable) {
                return Result.failure(t)
            }
        }
        return Result.failure(IllegalStateException("Shizuku UserService unreachable"))
    }

    private fun clearCachedService(
        expectedService: IPrismShizukuService? = null,
        expectedConn: ServiceConnection? = null,
    ) {
        val staleConn: ServiceConnection?
        synchronized(binderLock) {
            val matchesService = expectedService == null || remoteService === expectedService
            val matchesConn = expectedConn == null || serviceConnection === expectedConn
            if (!matchesService || !matchesConn) return
            staleConn = serviceConnection
            serviceConnection = null
            remoteBinder = null
            remoteService = null
        }
        if (staleConn != null && expectedConn == null) {
            unbindQuietly(staleConn)
        }
    }

    private fun unbindQuietly(conn: ServiceConnection) {
        runCatching { Shizuku.unbindUserService(buildUserServiceArgs(), conn, true) }
    }

    private fun isShizukuInstalled(): Boolean = getPackageInfoCompat(SHIZUKU_MANAGER_PACKAGE) != null

    private fun hasShizukuPermission(): Boolean =
        runCatching {
            !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)

    private fun isAuthorizedNow(): Boolean =
        runCatching { Shizuku.pingBinder() }.getOrDefault(false) && hasShizukuPermission()

    private fun getPackageInfoCompat(packageName: String) =
        runCatching {
            val pm = context.packageManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(packageName, 0)
            }
        }.getOrNull()

    private fun buildUserServiceArgs(): Shizuku.UserServiceArgs {
        val isDebuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        val appVersionCode = getPackageInfoCompat(context.packageName)?.longVersionCode?.toInt() ?: 1

        return Shizuku
            .UserServiceArgs(
                ComponentName(context.packageName, PrismShizukuUserService::class.java.name),
            ).daemon(false)
            .processNameSuffix("shizuku_service")
            .debuggable(isDebuggable)
            .version(appVersionCode)
    }

    private suspend fun getUserService(): IPrismShizukuService? =
        serviceMutex.withLock {
            val existingConn: ServiceConnection?
            synchronized(binderLock) {
                val cachedBinder = remoteBinder
                val cachedService = remoteService
                if (cachedBinder != null && cachedBinder.pingBinder() && cachedService != null) {
                    return@withLock cachedService
                }
                existingConn = serviceConnection
                serviceConnection = null
                remoteBinder = null
                remoteService = null
            }
            if (existingConn != null) {
                unbindQuietly(existingConn)
            }

            val bound = bindUserService() ?: return@withLock null
            synchronized(binderLock) {
                remoteBinder = bound.binder
                remoteService = bound.service
                serviceConnection = bound.conn
            }
            bound.service
        }

    private data class BoundShizukuService(
        val binder: IBinder,
        val service: IPrismShizukuService,
        val conn: ServiceConnection,
    )

    private suspend fun bindUserService(): BoundShizukuService? =
        withTimeoutOrNull(SERVICE_BIND_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                val args = buildUserServiceArgs()
                val conn =
                    object : ServiceConnection {
                        override fun onServiceConnected(
                            name: ComponentName?,
                            binder: IBinder?,
                        ) {
                            if (binder == null || !binder.pingBinder()) {
                                runCatching { Shizuku.unbindUserService(args, this, true) }
                                if (cont.isActive) cont.resume(null)
                                return
                            }
                            if (cont.isActive) {
                                val svc = IPrismShizukuService.Stub.asInterface(binder)
                                cont.resume(BoundShizukuService(binder, svc, this))
                            } else {
                                runCatching { Shizuku.unbindUserService(args, this, true) }
                            }
                        }

                        override fun onServiceDisconnected(name: ComponentName?) {
                            clearCachedService(expectedConn = this)
                        }
                    }

                cont.invokeOnCancellation {
                    runCatching { Shizuku.unbindUserService(args, conn, true) }
                }

                try {
                    Shizuku.bindUserService(args, conn)
                } catch (_: Throwable) {
                    if (cont.isActive) cont.resume(null)
                }
            }
        }

    companion object {
        const val SHIZUKU_MANAGER_PACKAGE = "moe.shizuku.privileged.api"
        const val REQUEST_CODE_SHIZUKU = 2001
        private const val SERVICE_BIND_TIMEOUT_MS = 5_000L
    }
}
