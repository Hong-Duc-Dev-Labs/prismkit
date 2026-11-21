package com.prismkit.toolbox.feature.overlay.metrics

import com.prismkit.toolbox.model.PrivilegeMode
import com.prismkit.toolbox.privilege.PrivilegeManager
import com.prismkit.toolbox.privilege.PrivilegePathValidator
import com.prismkit.toolbox.privilege.RawSystemMetricsSnapshot
import com.prismkit.toolbox.privilege.SurfaceFlingerLayerSelector
import com.topjohnwu.superuser.Shell
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class OverlayMetrics(
    val fps: Float? = null,
    val cpuUsagePercent: Float? = null,
    val cpuFreqMhz: Int? = null,
    val tempCelsius: Float? = null,
    val source: PrivilegeMode = PrivilegeMode.STANDARD,
    val warnings: List<String> = emptyList(),
    val sampledAtEpochMs: Long = System.currentTimeMillis(),
)

object OverlayMetricWarnings {
    const val PROC_STAT_DENIED = "proc_stat_denied"
    const val CPU_FREQ_DENIED = "cpufreq_denied"
    const val THERMAL_DENIED = "thermal_denied"
    const val SURFACE_FLINGER_UNAVAILABLE = "surfaceflinger_unavailable"
    const val PRIVILEGE_REQUIRED = "privilege_required"
    const val BACKEND_ERROR = "backend_error"
}

interface MetricsCollector : AutoCloseable {
    val sourceMode: PrivilegeMode

    suspend fun sample(): OverlayMetrics
}

private class SnapshotMetricsProcessor {
    private var previousCpuStat: CpuStatSnapshot? = null
    private var cachedSurfaceLayer: String? = null
    private var lastLayerDiscoveryMs: Long = 0L
    private var lastLayerMatched: Boolean = true

    fun currentLayerHint(nowElapsedMs: Long): String? {
        val expired = nowElapsedMs - lastLayerDiscoveryMs >= LAYER_REDISCOVERY_INTERVAL_MS
        if (!lastLayerMatched || expired) {
            return null
        }
        return cachedSurfaceLayer
    }

    fun process(
        snapshot: RawSystemMetricsSnapshot,
        source: PrivilegeMode,
        nowElapsedMs: Long,
        usedHint: Boolean = false,
    ): OverlayMetrics {
        val warnings = LinkedHashSet<String>(snapshot.warnings)

        val currentCpu = snapshot.procStat?.let(CpuStatParser::parseAggregate)
        val cpuUsage =
            if (currentCpu != null) {
                warnings.remove(OverlayMetricWarnings.PROC_STAT_DENIED)
                val prev = previousCpuStat
                previousCpuStat = currentCpu
                prev?.let { CpuStatParser.calculateUsagePercent(it, currentCpu) }
            } else {
                warnings += OverlayMetricWarnings.PROC_STAT_DENIED
                null
            }

        val cpuFreqMhz = CpuFreqParser.parseMaxMhz(snapshot.cpuFreqKhzSamples)
        if (cpuFreqMhz != null) {
            warnings.remove(OverlayMetricWarnings.CPU_FREQ_DENIED)
        } else {
            warnings += OverlayMetricWarnings.CPU_FREQ_DENIED
        }

        val tempCelsius =
            ThermalParser.parseSysfsThermalZones(snapshot.thermalZoneSamples)
                ?: snapshot.thermalServiceOutput?.let(ThermalParser::parseThermalServiceOutput)
        if (tempCelsius != null) {
            warnings.remove(OverlayMetricWarnings.THERMAL_DENIED)
        } else {
            warnings += OverlayMetricWarnings.THERMAL_DENIED
        }

        val nowNanos = snapshot.sampleTimeNanos.takeIf { it > 0L }
        val sfResult =
            if (snapshot.surfaceLatencyLines.isNotEmpty()) {
                SurfaceFlingerLatencyParser.parse(snapshot.surfaceLatencyLines, nowNanos = nowNanos)
            } else {
                null
            }

        if (sfResult != null && sfResult.layerMatched) {
            val resolved = snapshot.resolvedSurfaceLayer
            if (!resolved.isNullOrBlank()) {
                if (!usedHint || cachedSurfaceLayer != resolved || lastLayerDiscoveryMs == 0L) {
                    lastLayerDiscoveryMs = nowElapsedMs
                }
                cachedSurfaceLayer = resolved
            }
            lastLayerMatched = true
        } else {
            cachedSurfaceLayer = null
            lastLayerMatched = false
        }

        val fps = sfResult?.fps
        if (fps != null) {
            warnings.remove(OverlayMetricWarnings.SURFACE_FLINGER_UNAVAILABLE)
        } else {
            warnings += OverlayMetricWarnings.SURFACE_FLINGER_UNAVAILABLE
        }

        return OverlayMetrics(
            fps = fps,
            cpuUsagePercent = cpuUsage,
            cpuFreqMhz = cpuFreqMhz,
            tempCelsius = tempCelsius,
            source = source,
            warnings = warnings.toList(),
            sampledAtEpochMs = System.currentTimeMillis(),
        )
    }

    private companion object {
        const val LAYER_REDISCOVERY_INTERVAL_MS = 2_000L
    }
}

class RootMetricsCollector(
    private val elapsedRealtimeProvider: () -> Long = { System.nanoTime() / 1_000_000L },
    private val nanoTimeProvider: () -> Long = { System.nanoTime() },
) : MetricsCollector {
    override val sourceMode: PrivilegeMode = PrivilegeMode.ROOT

    private val shellMutex = Mutex()
    private val processor = SnapshotMetricsProcessor()
    private val closed = AtomicBoolean(false)

    @Volatile
    private var shell: Shell? = null

    override suspend fun sample(): OverlayMetrics =
        withContext(Dispatchers.IO) {
            if (closed.get()) {
                return@withContext errorMetrics(PrivilegeMode.ROOT)
            }

            shellMutex.withLock {
                if (closed.get()) {
                    return@withLock errorMetrics(PrivilegeMode.ROOT)
                }

                val rootShell =
                    obtainRootShell()
                        ?: return@withLock errorMetrics(PrivilegeMode.ROOT)

                val nowMs = elapsedRealtimeProvider()
                val layerHint = processor.currentLayerHint(nowMs)
                val snapshot = collectViaShell(rootShell, layerHint)
                processor.process(
                    snapshot = snapshot,
                    source = PrivilegeMode.ROOT,
                    nowElapsedMs = nowMs,
                    usedHint = layerHint != null,
                )
            }
        }

    private fun obtainRootShell(): Shell? {
        val current = shell
        if (current != null && current.isAlive && current.isRoot) {
            return current
        }
        runCatching { current?.close() }
        shell = null
        if (closed.get()) return null

        val created =
            runCatching {
                Shell.Builder
                    .create()
                    .setFlags(Shell.FLAG_MOUNT_MASTER)
                    .setTimeout(5)
                    .build()
            }.getOrNull()

        if (created == null || !created.isRoot || closed.get()) {
            runCatching { created?.close() }
            return null
        }
        shell = created
        return created
    }

    private fun collectViaShell(
        rootShell: Shell,
        layerHint: String?,
    ): RawSystemMetricsSnapshot {
        val warnings = mutableListOf<String>()

        val procStatOut = execLines(rootShell, "head -n 64 /proc/stat 2>/dev/null")
        val procStat = procStatOut.takeIf { it.isNotEmpty() }?.joinToString("\n")
        if (procStat == null) {
            warnings += OverlayMetricWarnings.PROC_STAT_DENIED
        }

        var cpuFreqLines =
            execLines(
                rootShell,
                "for f in /sys/devices/system/cpu/cpufreq/policy*/scaling_cur_freq; do " +
                    "cat \"\$f\" 2>/dev/null; done; true",
            )
        if (cpuFreqLines.isEmpty()) {
            cpuFreqLines =
                execLines(
                    rootShell,
                    "for f in /sys/devices/system/cpu/cpu*/cpufreq/scaling_cur_freq; do " +
                        "cat \"\$f\" 2>/dev/null; done; true",
                )
        }
        if (cpuFreqLines.isEmpty()) {
            warnings += OverlayMetricWarnings.CPU_FREQ_DENIED
        }

        val thermalRawLines =
            execLines(
                rootShell,
                "for z in /sys/class/thermal/thermal_zone*; do " +
                    "t=\$(cat \"\$z/type\" 2>/dev/null); " +
                    "v=\$(cat \"\$z/temp\" 2>/dev/null); " +
                    "if [ -n \"\$t\" ] && [ -n \"\$v\" ]; then printf '%s\\t%s\\n' \"\$t\" \"\$v\"; fi; " +
                    "done; true",
            )
        val thermalZones =
            thermalRawLines.mapNotNull { line ->
                val tab = line.indexOf('\t')
                if (tab > 0 && tab < line.length - 1) {
                    line.substring(0, tab) to line.substring(tab + 1)
                } else {
                    null
                }
            }
        var thermalServiceOutput: String? = null
        if (ThermalParser.parseSysfsThermalZones(thermalZones) == null) {
            val serviceLines = execLines(rootShell, "dumpsys thermalservice 2>/dev/null")
            if (serviceLines.isNotEmpty()) {
                thermalServiceOutput = serviceLines.joinToString("\n")
            } else if (thermalZones.isEmpty()) {
                warnings += OverlayMetricWarnings.THERMAL_DENIED
            }
        }

        val (resolvedLayer, latencyLines, sampleNanos) = sampleSurfaceFlingerViaShell(rootShell, layerHint)
        if (latencyLines.size < 2) {
            warnings += OverlayMetricWarnings.SURFACE_FLINGER_UNAVAILABLE
        }

        return RawSystemMetricsSnapshot(
            procStat = procStat,
            cpuFreqKhzSamples = cpuFreqLines,
            thermalZoneSamples = thermalZones,
            thermalServiceOutput = thermalServiceOutput,
            resolvedSurfaceLayer = resolvedLayer,
            surfaceLatencyLines = latencyLines,
            sampleTimeNanos = sampleNanos,
            warnings = warnings,
        )
    }

    private fun sampleSurfaceFlingerViaShell(
        rootShell: Shell,
        layerHint: String?,
    ): Triple<String?, List<String>, Long> {
        if (!layerHint.isNullOrBlank()) {
            val quotedHint = runCatching { PrivilegePathValidator.posixShellQuote(layerHint) }.getOrNull()
            if (quotedHint != null) {
                val lines = execLines(rootShell, "dumpsys SurfaceFlinger --latency $quotedHint 2>/dev/null")
                val ts = nanoTimeProvider()
                val parsed = SurfaceFlingerLatencyParser.parse(lines, nowNanos = ts)
                if (parsed != null && parsed.layerMatched) {
                    return Triple(layerHint, lines, ts)
                }
            }
        }

        val windowDisplays = execLines(rootShell, "dumpsys window displays 2>/dev/null")
        val focusedToken = SurfaceFlingerLayerSelector.extractFocusedWindowToken(windowDisplays)
        val sfList = execLines(rootShell, "dumpsys SurfaceFlinger --list 2>/dev/null")
        val candidates =
            SurfaceFlingerLayerSelector.selectCandidateLayers(
                listLines = sfList,
                focusedWindowToken = focusedToken,
                maxCandidates = 4,
            )

        var firstMatchedLayer: String? = null
        var firstMatchedLines: List<String> = emptyList()
        var firstMatchedTime = nanoTimeProvider()

        for (candidate in candidates.take(3)) {
            val quoted = runCatching { PrivilegePathValidator.posixShellQuote(candidate) }.getOrNull() ?: continue
            val lines = execLines(rootShell, "dumpsys SurfaceFlinger --latency $quoted 2>/dev/null")
            val ts = nanoTimeProvider()
            val parsed = SurfaceFlingerLatencyParser.parse(lines, nowNanos = ts) ?: continue
            if (parsed.layerMatched && parsed.frameCount > 0) {
                return Triple(candidate, lines, ts)
            }
            if (parsed.layerMatched && firstMatchedLayer == null) {
                firstMatchedLayer = candidate
                firstMatchedLines = lines
                firstMatchedTime = ts
            }
        }

        return if (firstMatchedLayer != null) {
            Triple(firstMatchedLayer, firstMatchedLines, firstMatchedTime)
        } else {
            Triple(null, emptyList(), nanoTimeProvider())
        }
    }

    private fun execLines(
        rootShell: Shell,
        command: String,
    ): List<String> {
        val stdout = BoundedOutputList(MAX_SHELL_OUTPUT_BYTES)
        val result =
            runCatching {
                rootShell.newJob().add(command).to(stdout).exec()
            }.getOrNull() ?: return emptyList()
        return if (result.isSuccess || stdout.isNotEmpty()) stdout.toList() else emptyList()
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            val oldShell = shell
            shell = null
            if (oldShell != null) {
                thread(start = true, isDaemon = true, name = "prism-root-shell-close") {
                    runCatching { oldShell.close() }
                }
            }
        }
    }

    private class BoundedOutputList(
        private val maxBytes: Int,
    ) : AbstractMutableList<String>() {
        private val lines = ArrayList<String>()
        private var usedBytes = 0

        override val size: Int
            get() = lines.size

        override fun get(index: Int): String = lines[index]

        override fun add(
            index: Int,
            element: String,
        ) {
            val cost = element.length + 1
            if (usedBytes + cost <= maxBytes) {
                lines.add(index, element)
                usedBytes += cost
            }
        }

        override fun removeAt(index: Int): String = lines.removeAt(index)

        override fun set(
            index: Int,
            element: String,
        ): String = lines.set(index, element)
    }

    private companion object {
        const val MAX_SHELL_OUTPUT_BYTES = 256 * 1024
    }
}

class ShizukuMetricsCollector(
    private val sampleProvider: suspend (String?) -> Result<RawSystemMetricsSnapshot>,
    private val elapsedRealtimeProvider: () -> Long = { System.nanoTime() / 1_000_000L },
) : MetricsCollector {
    constructor(privilegeManager: PrivilegeManager) : this(
        sampleProvider = { layerHint -> privilegeManager.sampleShizukuMetrics(layerHint) },
    )

    override val sourceMode: PrivilegeMode = PrivilegeMode.SHIZUKU

    private val processor = SnapshotMetricsProcessor()
    private val closed = AtomicBoolean(false)

    override suspend fun sample(): OverlayMetrics {
        if (closed.get()) {
            return errorMetrics(PrivilegeMode.SHIZUKU)
        }

        val nowMs = elapsedRealtimeProvider()
        val layerHint = processor.currentLayerHint(nowMs)
        val snapshotResult = sampleProvider(layerHint)
        return snapshotResult.fold(
            onSuccess = { snapshot ->
                processor.process(
                    snapshot = snapshot,
                    source = PrivilegeMode.SHIZUKU,
                    nowElapsedMs = nowMs,
                    usedHint = layerHint != null,
                )
            },
            onFailure = { errorMetrics(PrivilegeMode.SHIZUKU) },
        )
    }

    override fun close() {
        closed.set(true)
    }
}

private fun errorMetrics(source: PrivilegeMode): OverlayMetrics =
    OverlayMetrics(
        source = source,
        warnings = listOf(OverlayMetricWarnings.BACKEND_ERROR),
    )

class StandardMetricsCollector : MetricsCollector {
    override val sourceMode: PrivilegeMode = PrivilegeMode.STANDARD

    private var previousCpuStat: CpuStatSnapshot? = null
    private val closed = AtomicBoolean(false)

    override suspend fun sample(): OverlayMetrics =
        withContext(Dispatchers.IO) {
            if (closed.get()) {
                return@withContext OverlayMetrics(
                    source = PrivilegeMode.STANDARD,
                    warnings = listOf(OverlayMetricWarnings.PRIVILEGE_REQUIRED),
                )
            }

            val warnings = LinkedHashSet<String>()
            warnings += OverlayMetricWarnings.PRIVILEGE_REQUIRED

            val procStatText =
                runCatching {
                    val file = File("/proc/stat")
                    if (!file.canRead()) {
                        null
                    } else {
                        val sb = StringBuilder()
                        file.bufferedReader(Charsets.UTF_8).use { reader ->
                            while (sb.length < 32 * 1024) {
                                val line = reader.readLine() ?: break
                                if (!line.startsWith("cpu")) {
                                    if (sb.isNotEmpty()) break else continue
                                }
                                sb.append(line).append('\n')
                            }
                        }
                        sb.toString()
                    }
                }.getOrNull()
            val currentCpu = procStatText?.let(CpuStatParser::parseAggregate)
            val cpuUsage =
                if (currentCpu != null) {
                    val prev = previousCpuStat
                    previousCpuStat = currentCpu
                    prev?.let { CpuStatParser.calculateUsagePercent(it, currentCpu) }
                } else {
                    warnings += OverlayMetricWarnings.PROC_STAT_DENIED
                    null
                }

            val cpuFreqSamples =
                runCatching {
                    File("/sys/devices/system/cpu/cpufreq")
                        .listFiles { file -> file.isDirectory && file.name.startsWith("policy") }
                        ?.sortedBy { it.name }
                        ?.mapNotNull { dir ->
                            runCatching {
                                File(dir, "scaling_cur_freq")
                                    .takeIf { it.canRead() }
                                    ?.readText(Charsets.UTF_8)
                                    ?.trim()
                            }.getOrNull()
                        }.orEmpty()
                }.getOrDefault(emptyList())
            val cpuFreqMhz = CpuFreqParser.parseMaxMhz(cpuFreqSamples)
            if (cpuFreqMhz == null) {
                warnings += OverlayMetricWarnings.CPU_FREQ_DENIED
            }

            OverlayMetrics(
                fps = null,
                cpuUsagePercent = cpuUsage,
                cpuFreqMhz = cpuFreqMhz,
                tempCelsius = null,
                source = PrivilegeMode.STANDARD,
                warnings = warnings.toList(),
                sampledAtEpochMs = System.currentTimeMillis(),
            )
        }

    override fun close() {
        closed.set(true)
    }
}

object MetricsCollectorFactory {
    fun create(
        mode: PrivilegeMode,
        privilegeManager: PrivilegeManager,
    ): MetricsCollector =
        when (mode) {
            PrivilegeMode.ROOT -> RootMetricsCollector()
            PrivilegeMode.SHIZUKU -> ShizukuMetricsCollector(privilegeManager)
            PrivilegeMode.STANDARD -> StandardMetricsCollector()
        }
}
