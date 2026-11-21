package com.prismkit.toolbox.feature.overlay.service

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.prismkit.toolbox.feature.overlay.OverlayConfig
import com.prismkit.toolbox.feature.overlay.R
import com.prismkit.toolbox.feature.overlay.metrics.OverlayMetrics
import com.prismkit.toolbox.feature.overlay.relevantWarningsFor
import com.prismkit.toolbox.model.PrivilegeMode
import com.prismkit.toolbox.ui.theme.GoogleSansFlex
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun OverlayTelemetryPill(
    metrics: OverlayMetrics,
    config: OverlayConfig,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val scale = config.scale.coerceIn(OverlayConfig.MIN_SCALE, OverlayConfig.MAX_SCALE)
    val opacity = config.opacity.coerceIn(OverlayConfig.MIN_OPACITY, OverlayConfig.MAX_OPACITY)
    val shape = RoundedCornerShape((18f * scale).dp)

    val valueStyle =
        TextStyle(
            fontFamily = GoogleSansFlex,
            fontWeight = FontWeight.Bold,
            fontSize = (13.5f * scale).sp,
            lineHeight = (16f * scale).sp,
            fontFeatureSettings = "tnum",
        )
    val unitStyle =
        TextStyle(
            fontFamily = GoogleSansFlex,
            fontWeight = FontWeight.Medium,
            fontSize = (9.5f * scale).sp,
            lineHeight = (11f * scale).sp,
            fontFeatureSettings = "tnum",
        )

    val fpsValueText = metrics.fps?.roundToInt()?.toString() ?: "—"
    val fpsTint =
        when (val fps = metrics.fps) {
            null -> Color.White.copy(alpha = 0.72f)
            0f -> Color.White.copy(alpha = 0.85f)
            in 50f..Float.MAX_VALUE -> Color(0xFF4ADE80)
            in 30f..50f -> Color(0xFFFBBF24)
            else -> Color(0xFFF87171)
        }

    val cpuUsageText =
        metrics.cpuUsagePercent?.let { "${it.roundToInt()}%" } ?: "—"
    val cpuFreqText =
        metrics.cpuFreqMhz?.toString() ?: "—"
    val tempText =
        metrics.tempCelsius?.let { String.format(Locale.US, "%.1f°", it) } ?: "—"

    val relevantWarnings = metrics.relevantWarningsFor(config)
    val compactMetricKey =
        when {
            config.showFps || !config.hasAnyMetricEnabled -> COMPACT_FPS
            config.showCpuUsage -> COMPACT_CPU
            config.showCpuFreq -> COMPACT_MHZ
            else -> COMPACT_TEMP
        }

    val sourceTag =
        when (metrics.source) {
            PrivilegeMode.ROOT -> stringResource(R.string.overlay_tag_root)
            PrivilegeMode.SHIZUKU -> stringResource(R.string.overlay_tag_shizuku)
            PrivilegeMode.STANDARD -> stringResource(R.string.overlay_tag_standard)
        }

    Row(
        modifier =
            modifier
                .clip(shape)
                .background(Color.Black.copy(alpha = opacity))
                .border(width = 1.dp, color = Color.White.copy(alpha = 0.14f), shape = shape)
                .padding(horizontal = (11f * scale).dp, vertical = (7f * scale).dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy((10f * scale).dp),
    ) {
        if (config.showFps || !config.hasAnyMetricEnabled) {
            MetricCell(
                value = fpsValueText,
                label = stringResource(R.string.overlay_pill_fps),
                valueColor = fpsTint,
                valueStyle = valueStyle,
                unitStyle = unitStyle,
            )
        }

        if (config.showCpuUsage && (!compact || compactMetricKey == COMPACT_CPU)) {
            MetricCell(
                value = cpuUsageText,
                label = stringResource(R.string.overlay_pill_cpu),
                valueColor = Color.White,
                valueStyle = valueStyle,
                unitStyle = unitStyle,
            )
        }
        if (config.showCpuFreq && (!compact || compactMetricKey == COMPACT_MHZ)) {
            MetricCell(
                value = cpuFreqText,
                label = stringResource(R.string.overlay_pill_mhz),
                valueColor = Color(0xFF93C5FD),
                valueStyle = valueStyle,
                unitStyle = unitStyle,
            )
        }
        if (config.showTemp && (!compact || compactMetricKey == COMPACT_TEMP)) {
            MetricCell(
                value = tempText,
                label = stringResource(R.string.overlay_pill_temp),
                valueColor = Color(0xFFFCA5A5),
                valueStyle = valueStyle,
                unitStyle = unitStyle,
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy((4f * scale).dp),
            modifier =
                Modifier
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.11f))
                    .padding(horizontal = (6f * scale).dp, vertical = (3f * scale).dp),
        ) {
            Text(
                text = sourceTag,
                style =
                    MaterialTheme.typography.labelSmall.copy(
                        fontFamily = GoogleSansFlex,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = (9f * scale).sp,
                        lineHeight = (10f * scale).sp,
                    ),
                color = Color.White.copy(alpha = 0.88f),
                maxLines = 1,
            )
            if (relevantWarnings.isNotEmpty()) {
                Icon(
                    imageVector = Icons.Rounded.WarningAmber,
                    contentDescription = stringResource(R.string.overlay_pill_warning_cd),
                    tint = Color(0xFFFBBF24),
                    modifier = Modifier.size((11f * scale).dp),
                )
            }
        }
    }
}

private const val COMPACT_FPS = 0
private const val COMPACT_CPU = 1
private const val COMPACT_MHZ = 2
private const val COMPACT_TEMP = 3

@Composable
private fun MetricCell(
    value: String,
    label: String,
    valueColor: Color,
    valueStyle: TextStyle,
    unitStyle: TextStyle,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = value,
            style = valueStyle,
            color = valueColor,
            maxLines = 1,
        )
        Text(
            text = label,
            style = unitStyle,
            color = Color.White.copy(alpha = 0.65f),
            maxLines = 1,
        )
    }
}
