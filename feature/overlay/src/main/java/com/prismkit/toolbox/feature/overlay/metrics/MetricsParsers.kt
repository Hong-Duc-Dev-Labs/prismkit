package com.prismkit.toolbox.feature.overlay.metrics

import kotlin.math.abs

data class CpuStatSnapshot(
    val active: Long,
    val idle: Long,
    val total: Long,
)

object CpuStatParser {
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val CORE_LABEL_REGEX = Regex("^cpu(\\d+)$")

    fun parseAggregate(procStatContent: String): CpuStatSnapshot? {
        for (rawLine in procStatContent.lineSequence()) {
            val tokens = rawLine.trim().split(WHITESPACE_REGEX)
            if (tokens.firstOrNull() == "cpu") {
                return parseCpuTokens(tokens)
            }
        }
        return null
    }

    fun parsePerCore(procStatContent: String): Map<Int, CpuStatSnapshot> {
        val result = linkedMapOf<Int, CpuStatSnapshot>()
        for (rawLine in procStatContent.lineSequence()) {
            val tokens = rawLine.trim().split(WHITESPACE_REGEX)
            val label = tokens.firstOrNull() ?: continue
            val match = CORE_LABEL_REGEX.matchEntire(label) ?: continue
            val coreIndex = match.groupValues[1].toIntOrNull() ?: continue
            val snapshot = parseCpuTokens(tokens) ?: continue
            result[coreIndex] = snapshot
        }
        return result
    }

    fun calculateUsagePercent(
        previous: CpuStatSnapshot,
        current: CpuStatSnapshot,
    ): Float? {
        val totalDelta = current.total - previous.total
        if (totalDelta <= 0L) return null
        val idleDelta = current.idle - previous.idle
        val activeDelta = (totalDelta - idleDelta).coerceIn(0L, totalDelta)
        val percent = (activeDelta.toDouble() * 100.0) / totalDelta.toDouble()
        return percent.toFloat().coerceIn(0f, 100f)
    }

    private fun parseCpuTokens(tokens: List<String>): CpuStatSnapshot? {
        // /proc/stat CPU columns: label user nice system idle [iowait irq softirq steal [guest guest_nice]]
        if (tokens.size < 5) return null
        val fieldCount = minOf(tokens.size - 1, 8)
        val values = LongArray(8)
        for (i in 0 until fieldCount) {
            val parsed = tokens[i + 1].toLongOrNull() ?: return null
            if (parsed < 0L) return null
            values[i] = parsed
        }
        val user = values[0]
        val nice = values[1]
        val system = values[2]
        val idle = values[3]
        val iowait = values[4]
        val irq = values[5]
        val softirq = values[6]
        val steal = values[7]

        val idleTotal = idle + iowait
        val activeTotal = user + nice + system + irq + softirq + steal
        val total = activeTotal + idleTotal
        if (total < 0L) return null
        return CpuStatSnapshot(
            active = activeTotal,
            idle = idleTotal,
            total = total,
        )
    }
}

data class SurfaceFlingerLatencyResult(
    val fps: Float?,
    val refreshRateHz: Float?,
    val frameCount: Int,
    val layerMatched: Boolean,
)

object SurfaceFlingerLatencyParser {
    private val WHITESPACE_REGEX = Regex("\\s+")
    private const val NANOS_PER_SECOND = 1_000_000_000.0
    private const val MAX_RENDERED_FPS = 360f

    fun parse(
        lines: List<String>,
        nowNanos: Long? = null,
        windowNs: Long = 1_000_000_000L,
        idleGapNs: Long = 500_000_000L,
    ): SurfaceFlingerLatencyResult? {
        val nonBlank = lines.map { it.trim() }.filter { it.isNotEmpty() }
        if (nonBlank.isEmpty()) return null

        val refreshPeriodNs = nonBlank[0].toLongOrNull() ?: return null
        if (refreshPeriodNs <= 0L) return null
        val refreshRateHz = (NANOS_PER_SECOND / refreshPeriodNs.toDouble()).toFloat()

        var validThreeColumnRows = 0
        val rawActualTimestamps = ArrayList<Long>((nonBlank.size - 1).coerceAtLeast(0))
        for (i in 1 until nonBlank.size) {
            val cols = nonBlank[i].split(WHITESPACE_REGEX)
            if (cols.size != 3) continue
            val desiredNs = cols[0].toLongOrNull() ?: continue
            val actualNs = cols[1].toLongOrNull() ?: continue
            val readyNs = cols[2].toLongOrNull() ?: continue
            if (desiredNs < 0L || readyNs < 0L) continue
            validThreeColumnRows++
            if (actualNs <= 0L || actualNs == Long.MAX_VALUE) continue
            rawActualTimestamps += actualNs
        }

        if (validThreeColumnRows == 0) {
            return SurfaceFlingerLatencyResult(
                fps = null,
                refreshRateHz = refreshRateHz,
                frameCount = 0,
                layerMatched = false,
            )
        }

        if (rawActualTimestamps.isEmpty()) {
            return SurfaceFlingerLatencyResult(
                fps = 0f,
                refreshRateHz = refreshRateHz,
                frameCount = 0,
                layerMatched = true,
            )
        }

        val sortedUnique = rawActualTimestamps.distinct().sorted()
        val windowed =
            if (nowNanos != null) {
                val latest = sortedUnique.last()
                if (nowNanos - latest > windowNs) {
                    return SurfaceFlingerLatencyResult(
                        fps = 0f,
                        refreshRateHz = refreshRateHz,
                        frameCount = 0,
                        layerMatched = true,
                    )
                }
                val minTs = nowNanos - windowNs
                val maxTs = nowNanos + refreshPeriodNs
                sortedUnique.filter { it in minTs..maxTs }
            } else {
                sortedUnique
            }

        if (windowed.size < 2) {
            return SurfaceFlingerLatencyResult(
                fps = 0f,
                refreshRateHz = refreshRateHz,
                frameCount = windowed.size,
                layerMatched = true,
            )
        }

        var burstStartIndex = 0
        for (i in windowed.lastIndex downTo 1) {
            if (windowed[i] - windowed[i - 1] > idleGapNs) {
                burstStartIndex = i
                break
            }
        }
        val burst = windowed.subList(burstStartIndex, windowed.size)
        val spanNs = if (burst.size >= 2) burst.last() - burst.first() else 0L
        if (burst.size < 2 || spanNs <= 0L) {
            return SurfaceFlingerLatencyResult(
                fps = 0f,
                refreshRateHz = refreshRateHz,
                frameCount = burst.size,
                layerMatched = true,
            )
        }

        val computedFps =
            (((burst.size - 1).toDouble() * NANOS_PER_SECOND) / spanNs.toDouble())
                .toFloat()
                .coerceIn(0f, MAX_RENDERED_FPS)

        return SurfaceFlingerLatencyResult(
            fps = computedFps,
            refreshRateHz = refreshRateHz,
            frameCount = burst.size,
            layerMatched = true,
        )
    }
}

object CpuFreqParser {
    fun parseMaxMhz(khzSamples: List<String>): Int? {
        var maxKhz: Long? = null
        for (sample in khzSamples) {
            for (line in sample.lineSequence()) {
                val khz = line.trim().toLongOrNull() ?: continue
                if (khz > 0L && (maxKhz == null || khz > maxKhz)) {
                    maxKhz = khz
                }
            }
        }
        return maxKhz?.let { (it / 1000L).toInt() }?.takeIf { it > 0 }
    }
}

object ThermalParser {
    private const val MIN_VALID_TEMP_C = 5.0f
    private const val MAX_VALID_TEMP_C = 125.0f

    private val THERMAL_SERVICE_LINE_REGEX =
        Regex("""Temperature\{mValue=([-+]?\d+(?:\.\d+)?),\s*mType=(\d+),\s*mName=([^,]+),\s*mStatus=\d+\}""")

    fun normalizeTempCelsius(rawValue: Double): Float? {
        if (!rawValue.isFinite()) return null
        val normalized =
            when {
                abs(rawValue) >= 1000.0 -> rawValue / 1000.0
                abs(rawValue) >= 200.0 -> rawValue / 10.0
                else -> rawValue
            }.toFloat()
        return normalized.takeIf { it in MIN_VALID_TEMP_C..MAX_VALID_TEMP_C }
    }

    fun parseSysfsThermalZones(zoneTypeToTemp: List<Pair<String, String>>): Float? {
        var bestCpu: Pair<Int, Float>? = null
        var bestFallback: Pair<Int, Float>? = null

        for ((rawType, rawTemp) in zoneTypeToTemp) {
            val type = rawType.trim().lowercase()
            val rawNum = rawTemp.trim().toDoubleOrNull() ?: continue
            val tempC = normalizeTempCelsius(rawNum) ?: continue

            val cpuPriority = sysfsCpuPriority(type)
            if (cpuPriority != null) {
                if (bestCpu == null || cpuPriority < bestCpu.first ||
                    (cpuPriority == bestCpu.first && tempC > bestCpu.second)
                ) {
                    bestCpu = cpuPriority to tempC
                }
            } else {
                val fallbackPriority = sysfsFallbackPriority(type)
                if (bestFallback == null || fallbackPriority < bestFallback.first) {
                    bestFallback = fallbackPriority to tempC
                }
            }
        }
        return bestCpu?.second ?: bestFallback?.second
    }

    fun parseThermalServiceOutput(output: String): Float? {
        var best: Pair<Int, Float>? = null
        for (line in output.lineSequence()) {
            val match = THERMAL_SERVICE_LINE_REGEX.find(line) ?: continue
            val value = match.groupValues[1].toDoubleOrNull() ?: continue
            val type = match.groupValues[2].toIntOrNull() ?: continue
            val tempC = normalizeTempCelsius(value) ?: continue
            val priority =
                when (type) {
                    0 -> 0 // TYPE_CPU
                    1 -> 1 // TYPE_GPU
                    3 -> 2 // TYPE_SKIN
                    2 -> 3 // TYPE_BATTERY
                    else -> 4
                }
            if (best == null || priority < best.first) {
                best = priority to tempC
            }
        }
        return best?.second
    }

    private fun sysfsCpuPriority(type: String): Int? =
        when {
            "cpu" in type || "soc" in type || "ap" == type || type.startsWith("ap-") || type.startsWith("ap_") -> 0
            "cluster" in type || "big" in type || "little" in type || "prime" in type -> 1
            "tsens" in type || "mtktscpu" in type || "exynos" in type -> 2
            else -> null
        }

    private fun sysfsFallbackPriority(type: String): Int =
        when {
            "gpu" in type -> 0
            "skin" in type -> 1
            "battery" in type || "bat" == type -> 2
            else -> 3
        }
}
