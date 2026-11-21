package com.prismkit.toolbox.privilege

data class RawSystemMetricsSnapshot(
    val procStat: String? = null,
    val cpuFreqKhzSamples: List<String> = emptyList(),
    val thermalZoneSamples: List<Pair<String, String>> = emptyList(),
    val thermalServiceOutput: String? = null,
    val resolvedSurfaceLayer: String? = null,
    val surfaceLatencyLines: List<String> = emptyList(),
    val sampleTimeNanos: Long = 0L,
    val warnings: List<String> = emptyList(),
)

object SurfaceFlingerLayerSelector {
    const val OVERLAY_WINDOW_TITLE = "PrismKitOverlay"

    private const val MAX_LAYER_NAME_LENGTH = 512

    private val FOCUS_TOKEN_REGEX = Regex("""\bu\d+\s+([A-Za-z0-9._/$:-]+)""")

    private val LAYER_METADATA_MARKERS =
        listOf(
            " parentId=",
            " relativeParentId=",
            " !handle",
            " z=",
        )

    private val EXCLUDED_LAYER_MARKERS =
        listOf(
            OVERLAY_WINDOW_TITLE,
            "ActivityRecordInputSink",
            "ActivityRecord{",
            "DimTransitionLayer",
            "ScrimDimLayer",
            "StatusBar",
            "NavigationBar",
            "ImageWallpaper",
            "Wallpaper",
            "RecentsTransitionOverlay",
            "ScreenDecor",
            "CocktailBarService",
            "EdgePanel",
            "InputMethod",
            "NotificationShade",
            "HideDisplayCutout",
            "OneHanded",
            "Magnification",
            "Leaf:",
            "Task=",
            "DefaultTaskDisplayArea",
            "ChangeLeashAnchor",
            "FloatingLeashAnchor",
            "ImeContainer",
            "ImePlaceholder",
            "animation-leash",
            "transition-leash",
            "Gesture Monitor",
            "Sprite#",
            "[BBQ] Sprite",
            "WindowedMagnification",
            "WindowToken{",
            "Bounds for",
            "Starting ",
        )

    private val BUFFER_MARKERS =
        listOf(
            "\$_",
            "[BLAST]",
            "(BLAST)",
            "SurfaceView",
        )

    fun extractFocusedWindowToken(windowDisplaysOutput: List<String>): String? {
        val rawToken =
            firstValidFocusToken(windowDisplaysOutput, "mCurrentFocus=")
                ?: firstValidFocusToken(windowDisplaysOutput, "mFocusedApp=")
                ?: return null
        val slashIndex = rawToken.indexOf('/')
        if (slashIndex <= 0) return rawToken
        val pkg = rawToken.substring(0, slashIndex)
        val activity = rawToken.substring(slashIndex + 1)
        return if (activity.startsWith(".")) {
            "$pkg/$pkg$activity"
        } else {
            rawToken
        }
    }

    private fun firstValidFocusToken(
        lines: List<String>,
        marker: String,
    ): String? {
        for (line in lines) {
            if (marker !in line) continue
            val token = FOCUS_TOKEN_REGEX.find(line)?.groupValues?.getOrNull(1)?.trim()
            if (!token.isNullOrEmpty() && token != "null") {
                return token
            }
        }
        return null
    }

    fun normalizeLayerName(rawLine: String): String? {
        val trimmed = rawLine.trim()
        if (trimmed.isEmpty() || hasControlChars(trimmed)) return null

        var body = trimmed
        if (body.startsWith("RequestedLayerState{")) {
            body = body.removePrefix("RequestedLayerState{")
            if (body.endsWith("}")) {
                body = body.dropLast(1)
            }
        }

        var cutIndex = body.length
        for (marker in LAYER_METADATA_MARKERS) {
            val idx = body.indexOf(marker)
            if (idx in 0 until cutIndex) {
                cutIndex = idx
            }
        }
        val normalized = body.substring(0, cutIndex).trim()
        if (normalized.isEmpty() || hasControlChars(normalized) || normalized.length > MAX_LAYER_NAME_LENGTH) {
            return null
        }
        return normalized
    }

    private fun hasControlChars(value: String): Boolean =
        '\u0000' in value || '\n' in value || '\r' in value

    fun selectCandidateLayers(
        listLines: List<String>,
        focusedWindowToken: String? = null,
        maxCandidates: Int = 4,
    ): List<String> {
        if (maxCandidates <= 0 || listLines.isEmpty()) return emptyList()

        val focusedPackage =
            focusedWindowToken
                ?.substringBefore('/')
                ?.takeIf { it.isNotBlank() }

        val tier1Exact = mutableListOf<String>()
        val tier1Pkg = mutableListOf<String>()
        val tier2Buffer = mutableListOf<String>()
        val tier3Exact = mutableListOf<String>()
        val tier3Pkg = mutableListOf<String>()
        val tier4Fallback = mutableListOf<String>()

        val seen = HashSet<String>()
        for (line in listLines.asReversed()) {
            val layer = normalizeLayerName(line) ?: continue
            if (!seen.add(layer)) continue
            if (isExcludedLayer(layer)) continue

            val hasBuffer = BUFFER_MARKERS.any { marker -> marker in layer }
            val matchesExact =
                !focusedWindowToken.isNullOrBlank() && layer.contains(focusedWindowToken)
            val matchesPkg =
                !matchesExact && !focusedPackage.isNullOrBlank() && layer.contains(focusedPackage)

            when {
                matchesExact && hasBuffer -> tier1Exact += layer
                matchesPkg && hasBuffer -> tier1Pkg += layer
                hasBuffer && '/' in layer -> tier2Buffer += layer
                matchesExact -> tier3Exact += layer
                matchesPkg -> tier3Pkg += layer
                '/' in layer && '#' in layer -> tier4Fallback += layer
            }
        }

        val combined =
            buildList {
                addAll(tier1Exact)
                addAll(tier1Pkg)
                addAll(tier2Buffer)
                addAll(tier3Exact)
                addAll(tier3Pkg)
                addAll(tier4Fallback)
            }
        return combined.take(maxCandidates)
    }

    private fun isExcludedLayer(layer: String): Boolean =
        EXCLUDED_LAYER_MARKERS.any { marker -> marker in layer }
}
