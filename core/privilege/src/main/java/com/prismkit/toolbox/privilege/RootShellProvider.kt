package com.prismkit.toolbox.privilege

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.RemoteException
import android.util.Base64
import com.prismkit.toolbox.model.PrivilegeMode
import com.prismkit.toolbox.model.PrivilegeStatus
import com.prismkit.toolbox.model.ShellResult
import com.topjohnwu.superuser.Shell
import com.topjohnwu.superuser.ipc.RootService
import com.topjohnwu.superuser.nio.FileSystemManager
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class PrismRootFsService : RootService() {
    override fun onBind(intent: Intent): IBinder = FileSystemManager.getService()
}

class RootShellProvider(
    private val context: Context,
    private val allowAutoProbe: () -> Boolean = { true },
) : PrivilegeProvider {
    override val mode: PrivilegeMode = PrivilegeMode.ROOT

    private val fsMutex = Mutex()
    private val binderLock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var remoteBinder: IBinder? = null
    private var remoteFs: FileSystemManager? = null
    private var fsConnection: ServiceConnection? = null

    override suspend fun detectStatus(): PrivilegeStatus =
        withContext(Dispatchers.IO) {
            configureDefaultShell()
            val cached = runCatching { Shell.isAppGrantedRoot() }.getOrNull()
            val granted =
                when {
                    cached != null -> cached
                    allowAutoProbe() -> runCatching { Shell.getShell().isRoot }.getOrDefault(false)
                    else -> false
                }
            PrivilegeStatus(
                activeMode = if (granted) PrivilegeMode.ROOT else PrivilegeMode.STANDARD,
                rootGranted = granted,
            )
        }

    suspend fun requestRootAccess(): Boolean =
        withContext(Dispatchers.IO) {
            configureDefaultShell()
            runCatching {
                val cached = Shell.getCachedShell()
                if (cached != null && !cached.isRoot) {
                    cached.close()
                }
                Shell.getShell().isRoot
            }.getOrDefault(false)
        }

    override suspend fun exec(vararg argv: String): ShellResult =
        withContext(Dispatchers.IO) {
            execBounded(argv = argv, maxOutputBytes = MAX_SHELL_OUTPUT_BYTES)
        }

    private fun execBounded(
        argv: Array<out String>,
        maxOutputBytes: Int,
    ): ShellResult {
        if (argv.isEmpty()) {
            return ShellResult(exitCode = -1, stderr = listOf("Empty command"))
        }
        val quoted =
            runCatching {
                argv.joinToString(" ") { PrivilegePathValidator.posixShellQuote(it) }
            }.getOrElse { err ->
                return ShellResult(
                    exitCode = -1,
                    stderr = listOf(err.message ?: "Invalid command argument"),
                )
            }

        return runCatching {
            configureDefaultShell()
            val shell = Shell.getShell()
            if (!shell.isRoot) {
                return ShellResult(
                    exitCode = -1,
                    stderr = listOf("Root access not granted"),
                )
            }
            val stdout = BoundedLineList(maxOutputBytes)
            val stderr = BoundedLineList(maxOutputBytes)
            val result = Shell.cmd(quoted).to(stdout, stderr).exec()
            ShellResult(
                exitCode = result.code,
                stdout = stdout.toList(),
                stderr = stderr.toList(),
            )
        }.getOrElse { err ->
            ShellResult(
                exitCode = -1,
                stderr = listOf(err.message ?: "Root command execution failed"),
            )
        }
    }

    override suspend fun readFile(path: String): Result<ByteArray> =
        withContext(Dispatchers.IO) {
            val validPath = PrivilegePathValidator.validateReadPath(path).getOrElse { return@withContext Result.failure(it) }
            if (!isRootAvailable()) {
                return@withContext Result.failure(SecurityException("Root access not granted"))
            }

            // Try FileSystemManager NIO service (retrying once on DeadObjectException/RemoteException).
            for (attempt in 0 until 2) {
                val fs = getRemoteFs() ?: break
                try {
                    val file = fs.getFile(validPath)
                    val canonical = file.canonicalPath
                    if (!PrivilegePathValidator.isCanonicalPathAllowed(canonical, PrivilegePathValidator.ALLOWED_READ_PREFIXES)) {
                        return@withContext Result.failure(
                            SecurityException("Canonical path escapes allowed read prefixes: $canonical"),
                        )
                    }
                    val bytes =
                        file.newInputStream().use { input ->
                            readBoundedBytes(input, MAX_ROOT_READ_BYTES)
                        }
                    return@withContext Result.success(bytes)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: RemoteException) {
                    clearCachedFs(expectedFs = fs)
                    if (attempt == 1) break
                } catch (e: IllegalStateException) {
                    return@withContext Result.failure(e)
                } catch (e: FileNotFoundException) {
                    return@withContext Result.failure(e)
                } catch (e: SecurityException) {
                    return@withContext Result.failure(e)
                } catch (e: IOException) {
                    // Preserve IO errors (e.g., EACCES/ENOENT) rather than spawning an unbounded fallback read.
                    return@withContext Result.failure(e)
                }
            }

            readFileViaShellFallback(validPath)
        }

    private suspend fun readFileViaShellFallback(validPath: String): Result<ByteArray> {
        val realpathRes = exec("realpath", validPath)
        if (!realpathRes.isSuccess) {
            return Result.failure(
                IOException(realpathRes.stderrText.ifBlank { "Unable to resolve $validPath via root" }),
            )
        }
        val canonical = realpathRes.stdout.firstOrNull()?.trim().orEmpty()
        if (!PrivilegePathValidator.isCanonicalPathAllowed(canonical, PrivilegePathValidator.ALLOWED_READ_PREFIXES)) {
            return Result.failure(SecurityException("Canonical path escapes allowed read prefixes: $canonical"))
        }

        val sizeRes = exec("wc", "-c", canonical)
        val fileBytes = sizeRes.stdout.firstOrNull()?.trim()?.split(Regex("\\s+"))?.firstOrNull()?.toLongOrNull()
        if (fileBytes != null && fileBytes > MAX_ROOT_READ_BYTES) {
            return Result.failure(
                IllegalStateException("File exceeds maximum allowed size ($MAX_ROOT_READ_BYTES bytes)"),
            )
        }

        val base64Budget = (MAX_ROOT_READ_BYTES * 4 / 3) + 65_536
        val b64Res = execBounded(arrayOf("base64", canonical), maxOutputBytes = base64Budget)
        if (!b64Res.isSuccess) {
            return Result.failure(
                IOException(b64Res.stderrText.ifBlank { "Failed to read $validPath via root" }),
            )
        }
        return runCatching {
            val encoded = b64Res.stdout.joinToString("").trim()
            val decoded = Base64.decode(encoded, Base64.DEFAULT)
            if (decoded.size > MAX_ROOT_READ_BYTES) {
                throw IllegalStateException("File exceeds maximum allowed size ($MAX_ROOT_READ_BYTES bytes)")
            }
            decoded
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
            if (!isRootAvailable()) {
                return@withContext Result.failure(SecurityException("Root access not granted"))
            }

            if (exec("test", "-L", validPath).isSuccess) {
                return@withContext Result.failure(SecurityException("Refusing to write to symlink target: $validPath"))
            }

            val parentPath = File(validPath).parent
            if (!parentPath.isNullOrBlank()) {
                val mkdirRes = exec("mkdir", "-p", parentPath)
                if (!mkdirRes.isSuccess) {
                    return@withContext Result.failure(
                        IOException(mkdirRes.stderrText.ifBlank { "mkdir failed for $parentPath" }),
                    )
                }
                val realParentRes = exec("realpath", parentPath)
                val canonicalParent = realParentRes.stdout.firstOrNull()?.trim().orEmpty()
                if (!realParentRes.isSuccess ||
                    !PrivilegePathValidator.isCanonicalPathAllowed(canonicalParent, PrivilegePathValidator.ALLOWED_WRITE_PREFIXES)
                ) {
                    return@withContext Result.failure(
                        SecurityException("Canonical parent escapes allowed write prefixes: $canonicalParent"),
                    )
                }
            }

            var tmpPath = createExclusiveTempPath(validPath)
            var tryNio = true
            var attempts = 0
            while (tryNio && attempts < 2) {
                attempts++
                val fs = getRemoteFs() ?: break
                try {
                    fs.getFile(tmpPath).newOutputStream().use { out ->
                        out.write(bytes)
                        out.flush()
                    }
                    finalizeTmpFile(tmpPath, validPath, validMode)
                    return@withContext Result.success(Unit)
                } catch (e: CancellationException) {
                    withContext(NonCancellable) { cleanupRemoteTmp(tmpPath) }
                    throw e
                } catch (_: RemoteException) {
                    clearCachedFs(expectedFs = fs)
                } catch (_: Throwable) {
                    cleanupRemoteTmp(tmpPath)
                    tmpPath = createExclusiveTempPath(validPath)
                    tryNio = false
                }
            }

            writeFileViaStage(bytes, tmpPath, validPath, validMode)
        }

    private suspend fun createExclusiveTempPath(validPath: String): String {
        val mktempRes = exec("mktemp", "$validPath.prismkit.XXXXXX")
        val created = mktempRes.stdout.firstOrNull()?.trim()
        if (mktempRes.isSuccess && !created.isNullOrBlank()) {
            return created
        }
        return "$validPath.prismkit.${UUID.randomUUID()}.tmp"
    }

    private suspend fun writeFileViaStage(
        bytes: ByteArray,
        tmpPath: String,
        targetPath: String,
        modeOctal: String,
    ): Result<Unit> {
        val staged = File(context.cacheDir, "prism_stage_${UUID.randomUUID()}.tmp")
        return try {
            FileOutputStream(staged).use { out ->
                out.write(bytes)
                out.fd.sync()
            }
            val cpRes = exec("cp", staged.absolutePath, tmpPath)
            if (!cpRes.isSuccess) {
                cleanupRemoteTmp(tmpPath)
                return Result.failure(
                    IOException(cpRes.stderrText.ifBlank { "Failed to copy staged payload to $tmpPath" }),
                )
            }
            finalizeTmpFile(tmpPath, targetPath, modeOctal)
            Result.success(Unit)
        } catch (e: CancellationException) {
            withContext(NonCancellable) { cleanupRemoteTmp(tmpPath) }
            throw e
        } catch (t: Throwable) {
            cleanupRemoteTmp(tmpPath)
            Result.failure(t)
        } finally {
            staged.delete()
        }
    }

    override suspend fun grantAppPermission(permission: String): Result<Unit> {
        val argv = buildPermissionGrantArgv(context.packageName, permission).getOrElse { return Result.failure(it) }
        if (!isRootAvailable()) {
            return Result.failure(SecurityException("Root access not granted"))
        }
        val result = exec(*argv.toTypedArray())
        return if (result.isSuccess) {
            Result.success(Unit)
        } else {
            Result.failure(IOException(result.stderrText.ifBlank { "Root failed to grant $permission" }))
        }
    }

    fun close() {
        val conn: ServiceConnection?
        synchronized(binderLock) {
            conn = fsConnection
            fsConnection = null
            remoteBinder = null
            remoteFs = null
        }
        if (conn != null) {
            unbindAsync(conn)
        }
    }

    private fun isRootAvailable(): Boolean {
        configureDefaultShell()
        return runCatching { Shell.getShell().isRoot }.getOrDefault(false)
    }

    private suspend fun finalizeTmpFile(
        tmpPath: String,
        targetPath: String,
        modeOctal: String,
    ) {
        val chmodRes = exec("chmod", modeOctal, tmpPath)
        if (!chmodRes.isSuccess) {
            throw IOException(chmodRes.stderrText.ifBlank { "chmod $modeOctal failed on $tmpPath" })
        }
        val mvRes = exec("mv", "-f", tmpPath, targetPath)
        if (!mvRes.isSuccess) {
            throw IOException(mvRes.stderrText.ifBlank { "Atomic rename failed for $targetPath" })
        }
    }

    private suspend fun cleanupRemoteTmp(tmpPath: String) {
        runCatching { exec("rm", "-f", tmpPath) }
    }

    private fun clearCachedFs(
        expectedFs: FileSystemManager? = null,
        expectedConn: ServiceConnection? = null,
    ) {
        val staleConn: ServiceConnection?
        synchronized(binderLock) {
            val matchesFs = expectedFs == null || remoteFs === expectedFs
            val matchesConn = expectedConn == null || fsConnection === expectedConn
            if (!matchesFs || !matchesConn) return
            staleConn = fsConnection
            fsConnection = null
            remoteBinder = null
            remoteFs = null
        }
        if (staleConn != null && expectedConn == null) {
            unbindAsync(staleConn)
        }
    }

    private fun unbindAsync(conn: ServiceConnection) {
        mainHandler.post {
            runCatching { RootService.unbind(conn) }
        }
    }

    private suspend fun getRemoteFs(): FileSystemManager? =
        fsMutex.withLock {
            val existingConn: ServiceConnection?
            synchronized(binderLock) {
                val cachedBinder = remoteBinder
                val cachedFs = remoteFs
                if (cachedBinder != null && cachedBinder.pingBinder() && cachedFs != null) {
                    return@withLock cachedFs
                }
                existingConn = fsConnection
                fsConnection = null
                remoteBinder = null
                remoteFs = null
            }
            if (existingConn != null) {
                unbindAsync(existingConn)
            }

            val bound = bindRemoteFs() ?: return@withLock null
            synchronized(binderLock) {
                remoteBinder = bound.binder
                remoteFs = bound.fs
                fsConnection = bound.conn
            }
            bound.fs
        }

    private data class BoundRemoteFs(
        val binder: IBinder,
        val fs: FileSystemManager,
        val conn: ServiceConnection,
    )

    private suspend fun bindRemoteFs(): BoundRemoteFs? =
        withTimeoutOrNull(SERVICE_BIND_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                val intent = Intent(context.applicationContext, PrismRootFsService::class.java)
                val conn =
                    object : ServiceConnection {
                        override fun onServiceConnected(
                            name: ComponentName?,
                            service: IBinder?,
                        ) {
                            val fs = service?.let { runCatching { FileSystemManager.getRemote(it) }.getOrNull() }
                            if (service == null || fs == null) {
                                unbindAsync(this)
                                if (cont.isActive) cont.resume(null)
                                return
                            }
                            if (cont.isActive) {
                                cont.resume(BoundRemoteFs(service, fs, this))
                            } else {
                                unbindAsync(this)
                            }
                        }

                        override fun onServiceDisconnected(name: ComponentName?) {
                            clearCachedFs(expectedConn = this)
                        }
                    }

                cont.invokeOnCancellation {
                    unbindAsync(conn)
                }

                mainHandler.post {
                    try {
                        RootService.bind(intent, conn)
                    } catch (_: Throwable) {
                        if (cont.isActive) cont.resume(null)
                    }
                }
            }
        }

    companion object {
        private const val MAX_ROOT_READ_BYTES = 4 * 1024 * 1024
        private const val MAX_SHELL_OUTPUT_BYTES = 256 * 1024
        private const val SERVICE_BIND_TIMEOUT_MS = 5_000L
        private val configured = AtomicBoolean(false)

        fun configureDefaultShell() {
            if (!configured.compareAndSet(false, true)) return
            runCatching {
                Shell.setDefaultBuilder(
                    Shell.Builder
                        .create()
                        .setFlags(Shell.FLAG_MOUNT_MASTER)
                        .setTimeout(10),
                )
            }
        }
    }
}
