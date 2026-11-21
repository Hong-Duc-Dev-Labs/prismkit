package com.prismkit.toolbox.feature.payload.service

import android.Manifest
import android.app.DownloadManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.provider.DocumentsContract
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.prismkit.toolbox.feature.payload.R
import com.prismkit.toolbox.feature.payload.extractor.MediaStoreDownloadsOutputFactory
import com.prismkit.toolbox.feature.payload.extractor.OutputLocation
import com.prismkit.toolbox.feature.payload.extractor.PartitionDumpResult
import com.prismkit.toolbox.feature.payload.extractor.PartitionExtractor
import com.prismkit.toolbox.feature.payload.extractor.PartitionOutputFactory
import com.prismkit.toolbox.feature.payload.extractor.SafTreePartitionOutputFactory
import com.prismkit.toolbox.feature.payload.io.HttpRangeRandomAccessSource
import com.prismkit.toolbox.feature.payload.io.LocalFileRandomAccessSource
import com.prismkit.toolbox.feature.payload.io.RandomAccessSource
import com.prismkit.toolbox.feature.payload.parser.ParsedOtaPayload
import com.prismkit.toolbox.feature.payload.parser.PartitionEntry
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.Call

sealed interface PayloadSourceSpec {
    data class LocalUri(
        val uri: Uri,
        val displayName: String,
        val sizeBytes: Long,
    ) : PayloadSourceSpec

    data class RemoteUrl(
        val url: String,
        val userAgent: String,
    ) : PayloadSourceSpec
}

enum class PartitionDumpStatus {
    IDLE,
    QUEUED,
    EXTRACTING,
    DONE,
    FAILED,
    CANCELLED,
}

data class PartitionDumpState(
    val status: PartitionDumpStatus = PartitionDumpStatus.IDLE,
    val progressFraction: Float = 0f,
    val bytesWritten: Long = 0L,
    val totalBytes: Long = 0L,
    val sha256Hex: String? = null,
    val verified: Boolean = false,
    val outputLocation: OutputLocation? = null,
    val errorMessage: String? = null,
)

data class PayloadDumpRuntimeState(
    val parsedPayload: ParsedOtaPayload? = null,
    val sourceSpec: PayloadSourceSpec? = null,
    val isExtracting: Boolean = false,
    val activePartitionName: String? = null,
    val activeIndex: Int = 0,
    val totalToExtract: Int = 0,
    val activePartitionFraction: Float = 0f,
    val partitionStates: Map<String, PartitionDumpState> = emptyMap(),
    val lastCompletedResults: List<PartitionDumpResult> = emptyList(),
    val lastCustomTreeUri: Uri? = null,
    val serviceError: String? = null,
    val cancelledSignalCount: Int = 0,
)

data class PendingDumpJob(
    val sourceSpec: PayloadSourceSpec,
    val parsedPayload: ParsedOtaPayload,
    val partitionNames: List<String>,
    val customSaveTreeUri: Uri?,
)

object PayloadDumpSessionHolder {
    private val _state = MutableStateFlow(PayloadDumpRuntimeState())
    val state: StateFlow<PayloadDumpRuntimeState> = _state.asStateFlow()

    @Volatile
    private var pendingJob: PendingDumpJob? = null

    fun setParsedSession(
        parsedPayload: ParsedOtaPayload,
        sourceSpec: PayloadSourceSpec,
    ) {
        _state.update {
            it.copy(
                parsedPayload = parsedPayload,
                sourceSpec = sourceSpec,
                partitionStates = emptyMap(),
                lastCompletedResults = emptyList(),
                serviceError = null,
            )
        }
    }

    fun clearSession(): Boolean {
        if (_state.value.isExtracting) return false
        pendingJob = null
        _state.value = PayloadDumpRuntimeState()
        return true
    }

    fun enqueueDumpJob(job: PendingDumpJob): Boolean {
        if (_state.value.isExtracting) return false
        pendingJob = job
        _state.update { current ->
            val updatedMap = current.partitionStates.toMutableMap()
            job.partitionNames.forEach { name ->
                updatedMap[name] = PartitionDumpState(status = PartitionDumpStatus.QUEUED)
            }
            current.copy(
                parsedPayload = job.parsedPayload,
                sourceSpec = job.sourceSpec,
                isExtracting = true,
                activePartitionName = job.partitionNames.firstOrNull(),
                activeIndex = 0,
                totalToExtract = job.partitionNames.size,
                activePartitionFraction = 0f,
                partitionStates = updatedMap,
                lastCompletedResults = emptyList(),
                lastCustomTreeUri = job.customSaveTreeUri,
                serviceError = null,
            )
        }
        return true
    }

    fun consumeServiceError() {
        _state.update { it.copy(serviceError = null) }
    }

    internal fun consumePendingJob(): PendingDumpJob? {
        val job = pendingJob
        pendingJob = null
        return job
    }

    private inline fun updatePartitionState(
        name: String,
        crossinline transform: (PartitionDumpState?) -> PartitionDumpState,
        crossinline stateTransform: (PayloadDumpRuntimeState, Map<String, PartitionDumpState>) -> PayloadDumpRuntimeState =
            { current, map -> current.copy(partitionStates = map) },
    ) {
        _state.update { current ->
            val updatedMap = current.partitionStates.toMutableMap()
            updatedMap[name] = transform(updatedMap[name])
            stateTransform(current, updatedMap)
        }
    }

    internal fun markPartitionExtracting(
        name: String,
        index: Int,
        total: Int,
        totalBytes: Long,
    ) {
        updatePartitionState(
            name = name,
            transform = {
                PartitionDumpState(
                    status = PartitionDumpStatus.EXTRACTING,
                    progressFraction = 0f,
                    bytesWritten = 0L,
                    totalBytes = totalBytes,
                )
            },
            stateTransform = { current, map ->
                current.copy(
                    activePartitionName = name,
                    activeIndex = index,
                    totalToExtract = total,
                    activePartitionFraction = 0f,
                    partitionStates = map,
                )
            },
        )
    }

    internal fun updatePartitionProgress(
        name: String,
        fraction: Float,
        bytesWritten: Long,
        totalBytes: Long,
    ) {
        updatePartitionState(
            name = name,
            transform = { prev ->
                (prev ?: PartitionDumpState()).copy(
                    status = PartitionDumpStatus.EXTRACTING,
                    progressFraction = fraction,
                    bytesWritten = bytesWritten,
                    totalBytes = totalBytes,
                )
            },
            stateTransform = { current, map ->
                current.copy(
                    activePartitionFraction = fraction,
                    partitionStates = map,
                )
            },
        )
    }

    internal fun markPartitionDone(result: PartitionDumpResult) {
        updatePartitionState(
            name = result.partitionName,
            transform = {
                PartitionDumpState(
                    status = PartitionDumpStatus.DONE,
                    progressFraction = 1f,
                    bytesWritten = result.sizeBytes,
                    totalBytes = result.sizeBytes,
                    sha256Hex = result.sha256Hex,
                    verified = result.verified,
                    outputLocation = result.outputLocation,
                )
            },
            stateTransform = { current, map ->
                current.copy(
                    partitionStates = map,
                    lastCompletedResults = current.lastCompletedResults + result,
                )
            },
        )
    }

    internal fun markPartitionFailed(
        name: String,
        message: String,
    ) {
        updatePartitionState(
            name = name,
            transform = {
                PartitionDumpState(
                    status = PartitionDumpStatus.FAILED,
                    errorMessage = message,
                )
            },
        )
    }

    internal fun markCancelled(remainingNames: List<String>) {
        _state.update { current ->
            val updatedMap = current.partitionStates.toMutableMap()
            remainingNames.forEach { name ->
                val prev = updatedMap[name]
                if (prev == null || prev.status == PartitionDumpStatus.QUEUED || prev.status == PartitionDumpStatus.EXTRACTING) {
                    updatedMap[name] = PartitionDumpState(status = PartitionDumpStatus.CANCELLED)
                }
            }
            current.copy(
                isExtracting = false,
                activePartitionName = null,
                partitionStates = updatedMap,
                cancelledSignalCount = current.cancelledSignalCount + 1,
            )
        }
    }

    internal fun finishExtraction(errorMessage: String? = null) {
        _state.update { current ->
            current.copy(
                isExtracting = false,
                activePartitionName = null,
                activePartitionFraction = 0f,
                serviceError = errorMessage,
            )
        }
    }
}

class PayloadSettingsStore(
    context: Context,
) {
    private val prefs =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadUserAgent(): String =
        prefs.getString(KEY_USER_AGENT, HttpRangeRandomAccessSource.DEFAULT_USER_AGENT)
            ?: HttpRangeRandomAccessSource.DEFAULT_USER_AGENT

    fun saveUserAgent(userAgent: String) {
        val value = userAgent.trim().ifEmpty { HttpRangeRandomAccessSource.DEFAULT_USER_AGENT }
        prefs.edit().putString(KEY_USER_AGENT, value).apply()
    }

    fun resetUserAgent(): String {
        prefs.edit().remove(KEY_USER_AGENT).apply()
        return HttpRangeRandomAccessSource.DEFAULT_USER_AGENT
    }

    fun loadSaveTreeUri(): Uri? =
        prefs.getString(KEY_SAVE_TREE_URI, null)
            ?.takeIf { it.isNotBlank() }
            ?.let(Uri::parse)

    fun loadSaveTreeLabel(): String? =
        prefs.getString(KEY_SAVE_TREE_LABEL, null)?.takeIf { it.isNotBlank() }

    fun saveCustomTree(
        uri: Uri,
        label: String,
    ) {
        prefs
            .edit()
            .putString(KEY_SAVE_TREE_URI, uri.toString())
            .putString(KEY_SAVE_TREE_LABEL, label)
            .apply()
    }

    fun clearCustomTree() {
        prefs
            .edit()
            .remove(KEY_SAVE_TREE_URI)
            .remove(KEY_SAVE_TREE_LABEL)
            .apply()
    }

    private companion object {
        const val PREFS_NAME = "prismkit_payload_prefs"
        const val KEY_USER_AGENT = "custom_user_agent"
        const val KEY_SAVE_TREE_URI = "custom_save_tree_uri"
        const val KEY_SAVE_TREE_LABEL = "custom_save_tree_label"
    }
}

object PayloadShareHelper {
    fun resolveShareUri(
        context: Context,
        location: OutputLocation,
    ): Uri? {
        location.contentUriString?.let { return runCatching { Uri.parse(it) }.getOrNull() }
        val file = location.file ?: return null
        if (!file.exists()) return null
        return runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        }.getOrNull()
    }

    fun buildShareChooserIntent(
        context: Context,
        locations: List<OutputLocation>,
        forNewTask: Boolean,
    ): Intent? {
        val uris = locations.mapNotNull { resolveShareUri(context, it) }
        if (uris.isEmpty()) return null
        val clip = ClipData.newRawUri("partition.img", uris.first())
        uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }

        val sendIntent =
            Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
                type = "application/octet-stream"
                if (uris.size == 1) {
                    putExtra(Intent.EXTRA_STREAM, uris.first())
                } else {
                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                }
                clipData = clip
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        return Intent.createChooser(sendIntent, context.getString(R.string.payload_share_chooser_title)).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (forNewTask) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }
}

class PayloadDumpService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stateLock = Any()

    @Volatile
    private var activeJob: Job? = null

    @Volatile
    private var activeProbeCall: Call? = null

    @Volatile
    private var activeSource: RandomAccessSource? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        ensureNotificationChannel()

        when (intent?.action) {
            ACTION_CANCEL_DUMP -> {
                cancelActiveExtraction()
                return START_NOT_STICKY
            }

            ACTION_START_DUMP, null -> {
                val job = PayloadDumpSessionHolder.consumePendingJob()
                startForegroundProgress(
                    title = getString(R.string.payload_title),
                    contentText = getString(R.string.payload_notif_progress_preparing),
                    progressPercent = 0,
                    indeterminate = true,
                )

                if (job == null) {
                    val hasRunningJob = synchronized(stateLock) { activeJob?.isActive == true }
                    if (!hasRunningJob) {
                        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                        stopSelf(startId)
                    }
                    return START_NOT_STICKY
                }

                val previousJob: Job?
                val launchedJob: Job
                synchronized(stateLock) {
                    previousJob = activeJob
                    cancelActiveHandlesLocked()
                    lateinit var created: Job
                    created =
                        serviceScope.launch(start = CoroutineStart.LAZY) {
                            executeDumpJob(job, startId, created)
                        }
                    activeJob = created
                    launchedJob = created
                }
                previousJob?.cancel()
                launchedJob.start()
                return START_NOT_STICKY
            }

            else -> return START_NOT_STICKY
        }
    }

    override fun onTimeout(
        startId: Int,
        fgsType: Int,
    ) {
        cancelActiveExtraction()
        stopSelf(startId)
    }

    override fun onDestroy() {
        synchronized(stateLock) {
            activeJob?.cancel()
            cancelActiveHandlesLocked()
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun cancelActiveHandlesLocked() {
        activeProbeCall?.cancel()
        activeProbeCall = null
        val src = activeSource
        activeSource = null
        runCatching { src?.close() }
    }

    private fun isCurrentJob(job: Job): Boolean =
        synchronized(stateLock) { activeJob === job }

    private fun cancelActiveExtraction() {
        val hadActiveJob: Boolean
        synchronized(stateLock) {
            val current = activeJob
            hadActiveJob = current?.isActive == true
            current?.cancel()
            cancelActiveHandlesLocked()
        }
        if (!hadActiveJob) {
            val state = PayloadDumpSessionHolder.state.value
            val remaining =
                state.partitionStates
                    .filterValues { it.status == PartitionDumpStatus.QUEUED || it.status == PartitionDumpStatus.EXTRACTING }
                    .keys
                    .toList()
            PayloadDumpSessionHolder.markCancelled(remaining)
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private suspend fun executeDumpJob(
        job: PendingDumpJob,
        startId: Int,
        thisJob: Job,
    ) {
        val partitionByName = job.parsedPayload.partitions.associateBy { it.name }
        val completedResults = mutableListOf<PartitionDumpResult>()
        val remainingNames = job.partitionNames.toMutableList()
        var fatalError: String? = null
        var wasCancelled = false

        try {
            val source = openSource(job.sourceSpec, thisJob)
            val attached =
                synchronized(stateLock) {
                    if (activeJob === thisJob && thisJob.isActive) {
                        activeSource = source
                        true
                    } else {
                        false
                    }
                }
            if (!attached) {
                runCatching { source.close() }
                throw CancellationException("Dump job superseded before start")
            }

            val outputFactory: PartitionOutputFactory =
                if (job.customSaveTreeUri != null) {
                    SafTreePartitionOutputFactory(this, job.customSaveTreeUri)
                } else {
                    MediaStoreDownloadsOutputFactory(this)
                }

            val totalCount = job.partitionNames.size
            for ((index, name) in job.partitionNames.withIndex()) {
                coroutineContext.ensureActive()
                val entry = partitionByName[name]
                if (entry == null) {
                    PayloadDumpSessionHolder.markPartitionFailed(name, "Partition not found in manifest")
                    remainingNames.remove(name)
                    continue
                }
                val result =
                    extractSinglePartition(
                        source = source,
                        job = job,
                        entry = entry,
                        index = index,
                        totalCount = totalCount,
                        outputFactory = outputFactory,
                    )
                if (result != null) {
                    completedResults += result
                }
                remainingNames.remove(name)
            }
        } catch (ce: CancellationException) {
            wasCancelled = true
            if (isCurrentJob(thisJob)) {
                PayloadDumpSessionHolder.markCancelled(remainingNames)
            }
            throw ce
        } catch (e: Exception) {
            fatalError = e.message ?: e.javaClass.simpleName
            if (isCurrentJob(thisJob)) {
                remainingNames.forEach { name ->
                    PayloadDumpSessionHolder.markPartitionFailed(name, fatalError)
                }
            }
        } finally {
            val shouldFinalizeUiAndService =
                synchronized(stateLock) {
                    if (activeJob === thisJob) {
                        activeJob = null
                        cancelActiveHandlesLocked()
                        true
                    } else {
                        false
                    }
                }
            if (shouldFinalizeUiAndService) {
                PayloadDumpSessionHolder.finishExtraction(if (wasCancelled) null else fatalError)
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                if (!wasCancelled && completedResults.isNotEmpty()) {
                    postCompletionNotification(completedResults, job.customSaveTreeUri)
                }
                stopSelf(startId)
            }
        }
    }

    private suspend fun extractSinglePartition(
        source: RandomAccessSource,
        job: PendingDumpJob,
        entry: PartitionEntry,
        index: Int,
        totalCount: Int,
        outputFactory: PartitionOutputFactory,
    ): PartitionDumpResult? {
        val name = entry.name
        var lastNotifUpdateMs = 0L
        PayloadDumpSessionHolder.markPartitionExtracting(
            name = name,
            index = index,
            total = totalCount,
            totalBytes = entry.sizeBytes,
        )
        updateProgressNotification(
            title = getString(R.string.payload_notif_progress_title, name, index + 1, totalCount),
            contentText = "0%",
            progressPercent = 0,
            indeterminate = entry.sizeBytes <= 0L,
        )
        return try {
            val result =
                PartitionExtractor.extract(
                    source = source,
                    dataSectionOffset = job.parsedPayload.metadata.payloadDataOffset,
                    blockSize = job.parsedPayload.metadata.blockSize,
                    partition = entry,
                    outputFactory = outputFactory,
                ) { progress ->
                    val fraction = progress.fraction
                    PayloadDumpSessionHolder.updatePartitionProgress(
                        name = name,
                        fraction = fraction,
                        bytesWritten = progress.bytesWritten,
                        totalBytes = progress.totalBytes,
                    )
                    val now = System.currentTimeMillis()
                    if (now - lastNotifUpdateMs >= 250L) {
                        lastNotifUpdateMs = now
                        val pct = (fraction * 100f).toInt().coerceIn(0, 100)
                        updateProgressNotification(
                            title = getString(R.string.payload_notif_progress_title, name, index + 1, totalCount),
                            contentText = "$pct%",
                            progressPercent = pct,
                            indeterminate = false,
                        )
                    }
                }
            PayloadDumpSessionHolder.markPartitionDone(result)
            result
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            PayloadDumpSessionHolder.markPartitionFailed(
                name = name,
                message = e.message ?: e.javaClass.simpleName,
            )
            null
        }
    }

    private fun openSource(
        spec: PayloadSourceSpec,
        thisJob: Job,
    ): RandomAccessSource =
        when (spec) {
            is PayloadSourceSpec.LocalUri -> {
                val pfd =
                    contentResolver.openFileDescriptor(spec.uri, "r")
                        ?: throw IllegalStateException("Cannot open local file descriptor for ${spec.displayName}")
                LocalFileRandomAccessSource.fromParcelFileDescriptor(pfd)
            }

            is PayloadSourceSpec.RemoteUrl ->
                HttpRangeRandomAccessSource.open(
                    url = spec.url,
                    userAgent = spec.userAgent,
                    onActiveCallChange = { call ->
                        synchronized(stateLock) {
                            if (activeJob === thisJob && thisJob.isActive) {
                                activeProbeCall = call
                            } else {
                                call?.cancel()
                            }
                        }
                    },
                )
        }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel =
                NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.payload_notif_channel_name),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = getString(R.string.payload_notif_channel_desc)
                }
            manager.createNotificationChannel(channel)
        }
    }

    private fun startForegroundProgress(
        title: String,
        contentText: String,
        progressPercent: Int,
        indeterminate: Boolean,
    ) {
        val notification = buildProgressNotification(title, contentText, progressPercent, indeterminate)
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID_PROGRESS,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
    }

    private fun updateProgressNotification(
        title: String,
        contentText: String,
        progressPercent: Int,
        indeterminate: Boolean,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val notification = buildProgressNotification(title, contentText, progressPercent, indeterminate)
        runCatching {
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID_PROGRESS, notification)
        }
    }

    private fun buildProgressNotification(
        title: String,
        contentText: String,
        progressPercent: Int,
        indeterminate: Boolean,
    ): Notification {
        val cancelIntent =
            Intent(this, PayloadDumpService::class.java).apply {
                action = ACTION_CANCEL_DUMP
            }
        val cancelPendingIntent =
            PendingIntent.getService(
                this,
                REQ_CANCEL,
                cancelIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, progressPercent.coerceIn(0, 100), indeterminate)
            .setContentIntent(createOpenAppPendingIntent())
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                getString(R.string.payload_notif_action_cancel),
                cancelPendingIntent,
            ).build()
    }

    private fun postCompletionNotification(
        results: List<PartitionDumpResult>,
        customTreeUri: Uri?,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val firstPath = results.first().outputLocation.displayPath
        val folderSummary =
            if (results.size == 1) {
                firstPath
            } else {
                firstPath.substringBeforeLast('/', firstPath)
            }
        val builder =
            NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(getString(R.string.payload_notif_complete_title, results.size))
                .setContentText(getString(R.string.payload_notif_complete_body, folderSummary))
                .setAutoCancel(true)
                .setContentIntent(createOpenAppPendingIntent())

        val openIntent = createOpenFolderIntent(customTreeUri)
        if (packageManager.resolveActivity(openIntent, 0) != null) {
            builder.addAction(
                android.R.drawable.ic_menu_view,
                getString(R.string.payload_notif_action_open_folder),
                activityPendingIntent(REQ_OPEN_FOLDER, openIntent),
            )
        }

        PayloadShareHelper.buildShareChooserIntent(
            context = this,
            locations = results.map { it.outputLocation },
            forNewTask = true,
        )?.let { shareIntent ->
            builder.addAction(
                android.R.drawable.ic_menu_share,
                getString(R.string.payload_notif_action_share),
                activityPendingIntent(REQ_SHARE, shareIntent),
            )
        }

        runCatching {
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID_COMPLETE, builder.build())
        }
    }

    private fun activityPendingIntent(
        requestCode: Int,
        intent: Intent,
    ): PendingIntent =
        PendingIntent.getActivity(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun createOpenAppPendingIntent(): PendingIntent? {
        val launchIntent =
            packageManager.getLaunchIntentForPackage(packageName)?.apply {
                putExtra(EXTRA_OPEN_TOOL, EXTRA_OPEN_TOOL_PAYLOAD)
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            } ?: return null
        return activityPendingIntent(REQ_OPEN_APP, launchIntent)
    }

    private fun createOpenFolderIntent(customTreeUri: Uri?): Intent {
        if (customTreeUri != null) {
            val documentUri =
                runCatching {
                    DocumentsContract.buildDocumentUriUsingTree(
                        customTreeUri,
                        DocumentsContract.getTreeDocumentId(customTreeUri),
                    )
                }.getOrDefault(customTreeUri)
            val safViewIntent =
                Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(documentUri, DocumentsContract.Document.MIME_TYPE_DIR)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            if (packageManager.resolveActivity(safViewIntent, 0) != null) {
                return safViewIntent
            }
        }
        return Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    companion object {
        const val ACTION_START_DUMP = "com.prismkit.toolbox.feature.payload.ACTION_START_DUMP"
        const val ACTION_CANCEL_DUMP = "com.prismkit.toolbox.feature.payload.ACTION_CANCEL_DUMP"
        const val EXTRA_OPEN_TOOL = "com.prismkit.toolbox.EXTRA_OPEN_TOOL"
        const val EXTRA_OPEN_TOOL_PAYLOAD = "payload"

        private const val CHANNEL_ID = "prismkit_payload_dump"
        private const val NOTIFICATION_ID_PROGRESS = 5001
        private const val NOTIFICATION_ID_COMPLETE = 5002
        private const val REQ_CANCEL = 5101
        private const val REQ_OPEN_APP = 5102
        private const val REQ_OPEN_FOLDER = 5103
        private const val REQ_SHARE = 5104
    }
}
