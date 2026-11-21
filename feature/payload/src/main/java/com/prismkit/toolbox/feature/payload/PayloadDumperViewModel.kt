package com.prismkit.toolbox.feature.payload

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.prismkit.toolbox.feature.payload.io.HttpRangeRandomAccessSource
import com.prismkit.toolbox.feature.payload.io.LocalFileRandomAccessSource
import com.prismkit.toolbox.feature.payload.parser.ParsedOtaPayload
import com.prismkit.toolbox.feature.payload.parser.PayloadHeaderParser
import com.prismkit.toolbox.feature.payload.service.PartitionDumpState
import com.prismkit.toolbox.feature.payload.service.PayloadDumpRuntimeState
import com.prismkit.toolbox.feature.payload.service.PayloadDumpService
import com.prismkit.toolbox.feature.payload.service.PayloadDumpSessionHolder
import com.prismkit.toolbox.feature.payload.service.PayloadSettingsStore
import com.prismkit.toolbox.feature.payload.service.PayloadSourceSpec
import com.prismkit.toolbox.feature.payload.service.PendingDumpJob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call

enum class PayloadSourceMode {
    LOCAL,
    URL,
}

enum class PayloadFeedback {
    PICK_SOURCE_FIRST,
    PARSE_SUCCESS,
    SESSION_CLEARED,
    CANNOT_CLEAR_WHILE_ACTIVE,
    BUSY_EXTRACTING,
    SELECT_PARTITION_FIRST,
    DUMP_STARTED,
    DUMP_CANCELLED,
    SETTINGS_SAVED,
    ERROR,
}

data class PayloadDumperUiState(
    val sourceMode: PayloadSourceMode = PayloadSourceMode.LOCAL,
    val selectedLocalUri: Uri? = null,
    val selectedLocalName: String? = null,
    val selectedLocalSizeBytes: Long = 0L,
    val remoteUrl: String = "",
    val customUserAgent: String = HttpRangeRandomAccessSource.DEFAULT_USER_AGENT,
    val customSaveTreeUri: Uri? = null,
    val customSaveFolderLabel: String? = null,
    val isParsing: Boolean = false,
    val parseError: String? = null,
    val parsedPayload: ParsedOtaPayload? = null,
    val searchQuery: String = "",
    val selectedPartitions: Set<String> = emptySet(),
    val isExtracting: Boolean = false,
    val activePartitionName: String? = null,
    val activeIndex: Int = 0,
    val totalToExtract: Int = 0,
    val activePartitionFraction: Float = 0f,
    val partitionStates: Map<String, PartitionDumpState> = emptyMap(),
    val feedback: PayloadFeedback? = null,
    val feedbackArg: String? = null,
    val feedbackCount: Int = 0,
)

class PayloadDumperViewModel(
    private val appContext: Context,
) : ViewModel() {
    private val settingsStore = PayloadSettingsStore(appContext)
    private val _uiState =
        MutableStateFlow(
            PayloadDumperUiState(
                customUserAgent = settingsStore.loadUserAgent(),
                customSaveTreeUri = settingsStore.loadSaveTreeUri(),
                customSaveFolderLabel = settingsStore.loadSaveTreeLabel(),
            ),
        )
    val uiState: StateFlow<PayloadDumperUiState> = _uiState.asStateFlow()

    private var parseJob: Job? = null
    private var lastHandledCancelSignalCount: Int = 0

    init {
        viewModelScope.launch {
            PayloadDumpSessionHolder.state.collect { runtime ->
                applyRuntimeState(runtime)
            }
        }
    }

    private fun applyRuntimeState(runtime: PayloadDumpRuntimeState) {
        val currentState = _uiState.value
        val showServiceError = runtime.serviceError != null && !runtime.isExtracting
        val cancelTriggered =
            runtime.cancelledSignalCount > lastHandledCancelSignalCount &&
                currentState.isExtracting &&
                !runtime.isExtracting
        lastHandledCancelSignalCount = runtime.cancelledSignalCount

        if (showServiceError) {
            PayloadDumpSessionHolder.consumeServiceError()
        }

        val localSpec = runtime.sourceSpec as? PayloadSourceSpec.LocalUri
        val remoteSpec = runtime.sourceSpec as? PayloadSourceSpec.RemoteUrl

        _uiState.update { state ->
            state.copy(
                parsedPayload = runtime.parsedPayload,
                selectedLocalUri = localSpec?.uri ?: state.selectedLocalUri,
                selectedLocalName = localSpec?.displayName ?: state.selectedLocalName,
                selectedLocalSizeBytes = localSpec?.sizeBytes ?: state.selectedLocalSizeBytes,
                remoteUrl = remoteSpec?.url ?: state.remoteUrl,
                isExtracting = runtime.isExtracting,
                activePartitionName = runtime.activePartitionName,
                activeIndex = runtime.activeIndex,
                totalToExtract = runtime.totalToExtract,
                activePartitionFraction = runtime.activePartitionFraction,
                partitionStates = runtime.partitionStates,
                feedback =
                    when {
                        cancelTriggered -> PayloadFeedback.DUMP_CANCELLED
                        showServiceError -> PayloadFeedback.ERROR
                        else -> state.feedback
                    },
                feedbackArg = if (showServiceError) runtime.serviceError else state.feedbackArg,
            )
        }
    }

    fun setSourceMode(mode: PayloadSourceMode) {
        _uiState.update { it.copy(sourceMode = mode, parseError = null) }
    }

    fun selectLocalFile(uri: Uri) {
        runCatching {
            appContext.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
        val (displayName, sizeBytes) = resolveDocumentMeta(uri)
        _uiState.update {
            it.copy(
                sourceMode = PayloadSourceMode.LOCAL,
                selectedLocalUri = uri,
                selectedLocalName = displayName,
                selectedLocalSizeBytes = sizeBytes,
                parseError = null,
            )
        }
    }

    fun updateRemoteUrl(url: String) {
        _uiState.update { it.copy(remoteUrl = url, parseError = null) }
    }

    fun parsePayload() {
        val current = _uiState.value
        if (current.isExtracting) {
            emitFeedback(PayloadFeedback.BUSY_EXTRACTING)
            return
        }
        val sourceSpec = resolveSourceSpec(current)
        if (sourceSpec == null) {
            emitFeedback(PayloadFeedback.PICK_SOURCE_FIRST)
            return
        }

        parseJob?.cancel()
        _uiState.update { it.copy(isParsing = true, parseError = null) }

        parseJob =
            viewModelScope.launch {
                try {
                    val parsed = parseHeaderFromSpec(sourceSpec)
                    PayloadDumpSessionHolder.setParsedSession(
                        parsedPayload = parsed,
                        sourceSpec = sourceSpec,
                    )
                    _uiState.update {
                        it.copy(
                            isParsing = false,
                            parseError = null,
                            parsedPayload = parsed,
                            selectedPartitions = emptySet(),
                            searchQuery = "",
                            feedback = PayloadFeedback.PARSE_SUCCESS,
                            feedbackCount = parsed.partitions.size,
                            feedbackArg = null,
                        )
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    val msg = e.message ?: e.javaClass.simpleName
                    _uiState.update {
                        it.copy(
                            isParsing = false,
                            parseError = msg,
                            feedback = PayloadFeedback.ERROR,
                            feedbackArg = msg,
                        )
                    }
                }
            }
    }

    private fun resolveSourceSpec(state: PayloadDumperUiState): PayloadSourceSpec? =
        when (state.sourceMode) {
            PayloadSourceMode.LOCAL ->
                state.selectedLocalUri?.let { uri ->
                    PayloadSourceSpec.LocalUri(
                        uri = uri,
                        displayName = state.selectedLocalName ?: "payload.bin",
                        sizeBytes = state.selectedLocalSizeBytes,
                    )
                }

            PayloadSourceMode.URL ->
                state.remoteUrl.trim().takeIf { it.isNotEmpty() }?.let { url ->
                    PayloadSourceSpec.RemoteUrl(
                        url = url,
                        userAgent = state.customUserAgent,
                    )
                }
        }

    private suspend fun parseHeaderFromSpec(sourceSpec: PayloadSourceSpec): ParsedOtaPayload =
        withContext(Dispatchers.IO) {
            when (sourceSpec) {
                is PayloadSourceSpec.LocalUri -> {
                    val pfd =
                        appContext.contentResolver.openFileDescriptor(sourceSpec.uri, "r")
                            ?: throw IllegalStateException("Cannot open selected file")
                    LocalFileRandomAccessSource.fromParcelFileDescriptor(pfd).use { src ->
                        PayloadHeaderParser.parse(src, sourceSpec.displayName)
                    }
                }

                is PayloadSourceSpec.RemoteUrl -> {
                    val fileName =
                        Uri.parse(sourceSpec.url).lastPathSegment?.takeIf { it.isNotBlank() }
                            ?: "payload.bin"
                    var activeProbeCall: Call? = null
                    val completionHandle =
                        coroutineContext[Job]?.invokeOnCompletion {
                            activeProbeCall?.cancel()
                        }
                    try {
                        HttpRangeRandomAccessSource.open(
                            url = sourceSpec.url,
                            userAgent = sourceSpec.userAgent,
                            onActiveCallChange = { call -> activeProbeCall = call },
                        ).use { src ->
                            PayloadHeaderParser.parse(src, fileName)
                        }
                    } finally {
                        completionHandle?.dispose()
                    }
                }
            }
        }

    fun clearSession() {
        parseJob?.cancel()
        if (!PayloadDumpSessionHolder.clearSession()) {
            emitFeedback(PayloadFeedback.CANNOT_CLEAR_WHILE_ACTIVE)
            return
        }
        _uiState.update {
            it.copy(
                isParsing = false,
                parseError = null,
                parsedPayload = null,
                selectedPartitions = emptySet(),
                searchQuery = "",
                partitionStates = emptyMap(),
                feedback = PayloadFeedback.SESSION_CLEARED,
                feedbackArg = null,
            )
        }
    }

    fun updateSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun togglePartitionSelection(partitionName: String) {
        _uiState.update { state ->
            val next = state.selectedPartitions.toMutableSet()
            if (!next.add(partitionName)) {
                next.remove(partitionName)
            }
            state.copy(selectedPartitions = next)
        }
    }

    fun selectAllFiltered(names: List<String>) {
        _uiState.update { state ->
            val current = state.selectedPartitions
            val allSelected = names.isNotEmpty() && names.all { it in current }
            val next = if (allSelected) current - names.toSet() else current + names
            state.copy(selectedPartitions = next)
        }
    }

    fun clearSelection() {
        _uiState.update { it.copy(selectedPartitions = emptySet()) }
    }

    fun startBatchExtraction() {
        val selected = _uiState.value.selectedPartitions.toList()
        if (selected.isEmpty()) {
            emitFeedback(PayloadFeedback.SELECT_PARTITION_FIRST)
            return
        }
        startExtractionFor(selected)
    }

    fun startSingleExtraction(partitionName: String) {
        startExtractionFor(listOf(partitionName))
    }

    private fun startExtractionFor(partitionNames: List<String>) {
        val current = _uiState.value
        val parsed = current.parsedPayload ?: return
        if (current.isExtracting) {
            emitFeedback(PayloadFeedback.BUSY_EXTRACTING)
            return
        }

        val orderedNames = parsed.partitions.map { it.name }.filter { it in partitionNames }
        if (orderedNames.isEmpty()) {
            emitFeedback(PayloadFeedback.SELECT_PARTITION_FIRST)
            return
        }

        val baseSpec =
            PayloadDumpSessionHolder.state.value.sourceSpec
                ?: resolveSourceSpec(current)
                ?: return
        val effectiveSpec =
            when (baseSpec) {
                is PayloadSourceSpec.RemoteUrl -> baseSpec.copy(userAgent = current.customUserAgent)
                is PayloadSourceSpec.LocalUri -> baseSpec
            }

        val job =
            PendingDumpJob(
                sourceSpec = effectiveSpec,
                parsedPayload = parsed,
                partitionNames = orderedNames,
                customSaveTreeUri = current.customSaveTreeUri,
            )
        if (!PayloadDumpSessionHolder.enqueueDumpJob(job)) {
            emitFeedback(PayloadFeedback.BUSY_EXTRACTING)
            return
        }

        val intent =
            Intent(appContext, PayloadDumpService::class.java).apply {
                action = PayloadDumpService.ACTION_START_DUMP
            }
        ContextCompat.startForegroundService(appContext, intent)
        _uiState.update {
            it.copy(
                feedback = PayloadFeedback.DUMP_STARTED,
                feedbackCount = orderedNames.size,
                feedbackArg = null,
            )
        }
    }

    fun cancelExtraction() {
        val intent =
            Intent(appContext, PayloadDumpService::class.java).apply {
                action = PayloadDumpService.ACTION_CANCEL_DUMP
            }
        appContext.startService(intent)
    }

    fun saveCustomUserAgent(userAgent: String) {
        settingsStore.saveUserAgent(userAgent)
        emitSettingsSaved { it.copy(customUserAgent = settingsStore.loadUserAgent()) }
    }

    fun resetUserAgent() {
        val defaultUa = settingsStore.resetUserAgent()
        emitSettingsSaved { it.copy(customUserAgent = defaultUa) }
    }

    fun setCustomSaveFolder(treeUri: Uri) {
        runCatching {
            appContext.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        val doc = DocumentFile.fromTreeUri(appContext, treeUri)
        val label = doc?.name?.takeIf { it.isNotBlank() } ?: treeUri.lastPathSegment ?: "SAF"
        settingsStore.saveCustomTree(treeUri, label)
        emitSettingsSaved { it.copy(customSaveTreeUri = treeUri, customSaveFolderLabel = label) }
    }

    fun resetSaveFolder() {
        settingsStore.clearCustomTree()
        emitSettingsSaved { it.copy(customSaveTreeUri = null, customSaveFolderLabel = null) }
    }

    private inline fun emitSettingsSaved(transform: (PayloadDumperUiState) -> PayloadDumperUiState) {
        _uiState.update { state ->
            transform(state).copy(
                feedback = PayloadFeedback.SETTINGS_SAVED,
                feedbackArg = null,
            )
        }
    }

    fun consumeFeedback() {
        _uiState.update { it.copy(feedback = null, feedbackArg = null, feedbackCount = 0) }
    }

    private fun emitFeedback(
        feedback: PayloadFeedback,
        arg: String? = null,
    ) {
        _uiState.update { it.copy(feedback = feedback, feedbackArg = arg) }
    }

    private fun resolveDocumentMeta(uri: Uri): Pair<String, Long> {
        var name: String? = null
        var size = 0L
        runCatching {
            appContext.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) name = cursor.getString(nameIdx)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
                }
            }
        }
        val fallbackName = uri.lastPathSegment?.substringAfterLast('/') ?: "payload.bin"
        return (name ?: fallbackName) to size
    }
}

class PayloadDumperViewModelFactory(
    private val appContext: Context,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T =
        PayloadDumperViewModel(appContext.applicationContext) as T
}
