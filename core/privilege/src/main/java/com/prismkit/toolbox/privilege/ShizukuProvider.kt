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

    override fun sampleSystemMetrics(surfaceLayerHint: String?): Bundle {
        val warnings = ArrayList<String>()

        val procStat =
            runCatching {
                readProcStatPrefix(File("/proc/stat"))
            }.getOrElse {
                warnings += WARNING_PROC_STAT_DENIED
                null
            }

        val cpuFreqSamples = ArrayList<String>()
        runCatching {
            val policyDirs =
                File("/sys/devices/system/cpu/cpufreq")
                    .listFiles { file -> file.isDirectory && file.name.startsWith("policy") }
                    ?.sortedBy { it.name }
                    .orEmpty()
            collectReadableTexts(policyDirs, "scaling_cur_freq", cpuFreqSamples)
            if (cpuFreqSamples.isEmpty()) {
                val cpuDirs =
                    File("/sys/devices/system/cpu")
                        .listFiles { file -> file.isDirectory && CPU_DIR_REGEX.matches(file.name) }
                        ?.sortedBy { it.name }
                        .orEmpty()
                collectReadableTexts(cpuDirs, "cpufreq/scaling_cur_freq", cpuFreqSamples)
            }
        }
        if (cpuFreqSamples.isEmpty()) {
            warnings += WARNING_CPU_FREQ_DENIED
        }

        val thermalSamples = ArrayList<String>()
        var thermalServiceOutput: String? = null
        runCatching {
            val zones =
                File("/sys/class/thermal")
                    .listFiles { file -> file.isDirectory && file.name.startsWith("thermal_zone") }
                    ?.sortedBy { it.name }
                    .orEmpty()
            for (zone in zones) {
                runCatching {
                    val typeFile = File(zone, "type")
                    val tempFile = File(zone, "temp")
                    if (typeFile.canRead() && tempFile.canRead()) {
                        val zoneType = typeFile.readText(Charsets.UTF_8).trim()
                        val zoneTemp = tempFile.readText(Charsets.UTF_8).trim()
                        if (zoneType.isNotEmpty() && zoneTemp.isNotEmpty()) {
                            thermalSamples += "$zoneType\t$zoneTemp"
                        }
                    }
                }
            }
        }
        if (!hasPlausibleThermalReading(thermalSamples)) {
            val serviceDump =
                runCatching {
                    runBoundedProcess(
                        argv = arrayOf("dumpsys", "thermalservice"),
                        timeoutSeconds = 2L,
                        maxOutputBytes = 64 * 1024,
                    )
                }.getOrNull()
            if (serviceDump != null && serviceDump.isSuccess && serviceDump.stdout.isNotEmpty()) {
                thermalServiceOutput = serviceDump.stdout.joinToString("\n")
            } else if (thermalSamples.isEmpty()) {
                warnings += WARNING_THERMAL_DENIED
            }
        }

        val (resolvedLayer, latencyLines, sampleTimeNanos) = sampleSurfaceFlingerLatency(surfaceLayerHint)
        if (latencyLines.size < 2) {
            warnings += WARNING_SURFACE_FLINGER_UNAVAILABLE
        }

        return Bundle().apply {
            putBoolean(KEY_OK, true)
            if (procStat != null) putString(KEY_PROC_STAT, procStat)
            putStringArrayList(KEY_CPU_FREQ_SAMPLES, cpuFreqSamples)
            putStringArrayList(KEY_THERMAL_SAMPLES, thermalSamples)
            if (thermalServiceOutput != null) putString(KEY_THERMAL_SERVICE_OUTPUT, thermalServiceOutput)
            if (resolvedLayer != null) putString(KEY_SURFACE_LAYER, resolvedLayer)
            putStringArrayList(KEY_SURFACE_LATENCY_LINES, ArrayList(latencyLines))
            putLong(KEY_SAMPLE_TIME_NANOS, sampleTimeNanos)
            putStringArrayList(KEY_WARNINGS, warnings)
        }
    }

    private fun sampleSurfaceFlingerLatency(
        surfaceLayerHint: String?,
    ): Triple<String?, List<String>, Long> {
        val hint =
            surfaceLayerHint
                ?.takeIf { it.isNotBlank() && '\u0000' !in it }
                ?.let(SurfaceFlingerLayerSelector::normalizeLayerName)

        if (hint != null) {
            val hintResult =
                runBoundedProcess(
                    argv = arrayOf("dumpsys", "SurfaceFlinger", "--latency", hint),
                    timeoutSeconds = 2L,
                    maxOutputBytes = 64 * 1024,
                )
            val hintTime = System.nanoTime()
            if (hintResult.isSuccess && hintResult.stdout.size >= 2) {
                return Triple(hint, hintResult.stdout, hintTime)
            }
        }

        val windowDisplays =
            runCatching {
                runBoundedProcess(
                    argv = arrayOf("dumpsys", "window", "displays"),
                    timeoutSeconds = 2L,
                    maxOutputBytes = 64 * 1024,
                ).stdout
            }.getOrDefault(emptyList())
        val focusedToken = SurfaceFlingerLayerSelector.extractFocusedWindowToken(windowDisplays)

        val listResult =
            runCatching {
                runBoundedProcess(
                    argv = arrayOf("dumpsys", "SurfaceFlinger", "--list"),
                    timeoutSeconds = 2L,
                    maxOutputBytes = 128 * 1024,
                )
            }.getOrNull()

        if (listResult == null || !listResult.isSuccess) {
            return Triple(null, emptyList(), System.nanoTime())
        }

        val candidates =
            SurfaceFlingerLayerSelector.selectCandidateLayers(
                listLines = listResult.stdout,
                focusedWindowToken = focusedToken,
                maxCandidates = 4,
            )

        var firstMatchedLayer: String? = null
        var firstMatchedLines: List<String> = emptyList()
        var firstMatchedTime = System.nanoTime()

        for (candidate in candidates.take(3)) {
            val res =
                runBoundedProcess(
                    argv = arrayOf("dumpsys", "SurfaceFlinger", "--latency", candidate),
                    timeoutSeconds = 2L,
                    maxOutputBytes = 64 * 1024,
                )
            val sampledAt = System.nanoTime()
            if (res.isSuccess && res.stdout.size >= 2) {
                if (hasLatencyFrameRows(res.stdout)) {
                    return Triple(candidate, res.stdout, sampledAt)
                }
                if (firstMatchedLayer == null) {
                    firstMatchedLayer = candidate
                    firstMatchedLines = res.stdout
                    firstMatchedTime = sampledAt
                }
            }
        }

        return if (firstMatchedLayer != null) {
            Triple(firstMatchedLayer, firstMatchedLines, firstMatchedTime)
        } else {
            Triple(null, emptyList(), System.nanoTime())
        }
    }

    private fun hasLatencyFrameRows(lines: List<String>): Boolean {
        if (lines.size < 2) return false
        for (i in 1 until lines.size) {
            val cols = lines[i].trim().split(WHITESPACE_REGEX)
            if (cols.size == 3) {
                val actual = cols[1].toLongOrNull() ?: continue
                if (actual > 0L && actual != Long.MAX_VALUE) {
                    return true
                }
            }
        }
        return false
    }

    private fun collectReadableTexts(
        dirs: List<File>,
        relativePath: String,
        sink: MutableList<String>,
    ) {
        for (dir in dirs) {
            runCatching {
                val file = File(dir, relativePath)
                if (file.canRead()) {
                    file.readText(Charsets.UTF_8).trim().takeIf { it.isNotEmpty() }?.let {
                        sink += it
                    }
                }
            }
        }
    }

    private fun readProcStatPrefix(file: File): String {
        val sb = StringBuilder()
        file.bufferedReader(Charsets.UTF_8).use { reader ->
            while (sb.length < MAX_PROC_STAT_CHARS) {
                val line = reader.readLine() ?: break
                if (!line.startsWith("cpu")) {
                    if (sb.isNotEmpty()) break else continue
                }
                sb.append(line).append('\n')
            }
        }
        return sb.toString()
    }

    private fun hasPlausibleThermalReading(samples: List<String>): Boolean =
        samples.any { entry ->
            val raw = entry.substringAfter('\t', "").trim().toDoubleOrNull()
            raw != null && raw > 0.0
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
        const val KEY_PROC_STAT = "proc_stat"
        const val KEY_CPU_FREQ_SAMPLES = "cpu_freq_samples"
        const val KEY_THERMAL_SAMPLES = "thermal_samples"
        const val KEY_THERMAL_SERVICE_OUTPUT = "thermal_service_output"
        const val KEY_SURFACE_LAYER = "surface_layer"
        const val KEY_SURFACE_LATENCY_LINES = "surface_latency_lines"
        const val KEY_SAMPLE_TIME_NANOS = "sample_time_nanos"
        const val KEY_WARNINGS = "warnings"
        const val WARNING_PROC_STAT_DENIED = "proc_stat_denied"
        const val WARNING_CPU_FREQ_DENIED = "cpufreq_denied"
        const val WARNING_THERMAL_DENIED = "thermal_denied"
        const val WARNING_SURFACE_FLINGER_UNAVAILABLE = "surfaceflinger_unavailable"
        const val MAX_BINDER_TRANSFER_BYTES = 512 * 1024
        private const val MAX_PROC_STAT_CHARS = 32 * 1024
        private val CPU_DIR_REGEX = Regex("^cpu\\d+$")
        private val WHITESPACE_REGEX = Regex("\\s+")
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

    suspend fun sampleSystemMetrics(surfaceLayerHint: String? = null): Result<RawSystemMetricsSnapshot> =
        withContext(Dispatchers.IO) {
            callServiceWithRetry { service ->
                val bundle = service.sampleSystemMetrics(surfaceLayerHint)
                if (!bundle.getBoolean(PrismShizukuUserService.KEY_OK, false)) {
                    throw IOException(
                        bundle.getString(PrismShizukuUserService.KEY_ERROR) ?: "Shizuku metrics probe failed",
                    )
                }
                val thermalPairs =
                    bundle
                        .getStringArrayList(PrismShizukuUserService.KEY_THERMAL_SAMPLES)
                        .orEmpty()
                        .mapNotNull { entry ->
                            val tab = entry.indexOf('\t')
                            if (tab > 0 && tab < entry.length - 1) {
                                entry.substring(0, tab) to entry.substring(tab + 1)
                            } else {
                                null
                            }
                        }
                RawSystemMetricsSnapshot(
                    procStat = bundle.getString(PrismShizukuUserService.KEY_PROC_STAT),
                    cpuFreqKhzSamples =
                        bundle.getStringArrayList(PrismShizukuUserService.KEY_CPU_FREQ_SAMPLES).orEmpty(),
                    thermalZoneSamples = thermalPairs,
                    thermalServiceOutput = bundle.getString(PrismShizukuUserService.KEY_THERMAL_SERVICE_OUTPUT),
                    resolvedSurfaceLayer = bundle.getString(PrismShizukuUserService.KEY_SURFACE_LAYER),
                    surfaceLatencyLines =
                        bundle.getStringArrayList(PrismShizukuUserService.KEY_SURFACE_LATENCY_LINES).orEmpty(),
                    sampleTimeNanos = bundle.getLong(PrismShizukuUserService.KEY_SAMPLE_TIME_NANOS, 0L),
                    warnings = bundle.getStringArrayList(PrismShizukuUserService.KEY_WARNINGS).orEmpty(),
                )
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
