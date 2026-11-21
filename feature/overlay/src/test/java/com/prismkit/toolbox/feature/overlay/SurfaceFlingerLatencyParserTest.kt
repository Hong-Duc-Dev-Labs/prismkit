package com.prismkit.toolbox.feature.overlay

import com.prismkit.toolbox.feature.overlay.metrics.OverlayMetricWarnings
import com.prismkit.toolbox.feature.overlay.metrics.ShizukuMetricsCollector
import com.prismkit.toolbox.feature.overlay.metrics.SurfaceFlingerLatencyParser
import com.prismkit.toolbox.model.PrivilegeMode
import com.prismkit.toolbox.privilege.RawSystemMetricsSnapshot
import com.prismkit.toolbox.privilege.SurfaceFlingerLayerSelector
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SurfaceFlingerLatencyParserTest {
    @Test
    fun calculates60Hz90Hz120HzAndVrrWithoutClippingToRefreshHeader() {
        val start = 10_000_000_000L

        val lines60 = buildLatencyFixture(periodNs = 16_666_666L, startNs = start, frameStepNs = 16_666_667L, count = 31)
        val res60 = SurfaceFlingerLatencyParser.parse(lines60, nowNanos = start + 500_000_000L)!!
        assertTrue(res60.layerMatched)
        assertEquals(60f, res60.fps!!, 0.2f)

        val lines90 = buildLatencyFixture(periodNs = 11_111_111L, startNs = start, frameStepNs = 11_111_111L, count = 46)
        val res90 = SurfaceFlingerLatencyParser.parse(lines90, nowNanos = start + 500_000_000L)!!
        assertEquals(90f, res90.fps!!, 0.3f)

        val lines120 = buildLatencyFixture(periodNs = 8_333_333L, startNs = start, frameStepNs = 8_333_333L, count = 61)
        val res120 = SurfaceFlingerLatencyParser.parse(lines120, nowNanos = start + 500_000_000L)!!
        assertEquals(120f, res120.fps!!, 0.4f)

        // VRR / LTPO Android 15 devices may emit 16666666 header while delivering 120Hz frames.
        val vrr120With60Header = buildLatencyFixture(periodNs = 16_666_666L, startNs = start, frameStepNs = 8_333_333L, count = 61)
        val resVrr = SurfaceFlingerLatencyParser.parse(vrr120With60Header, nowNanos = start + 500_000_000L)!!
        assertEquals(120f, resVrr.fps!!, 0.4f)
    }

    @Test
    fun parsesRealAndroid15LatencyFixtureWithPendingFenceSentinel() {
        val realCapture =
            listOf(
                "16666666",
                "23983794160614\t23983836828960\t23983795514229",
                "23983812157883\t23983853817652\t23983813729883",
                "23983829392191\t23983870276652\t23983830963537",
                "23983844258460\t23983887046306\t23983846223422",
                "23983864348345\t23983903700268\t23983866664691",
                "23983879712345\t23983920468075\t23983881616537",
                "23983897168037\t23983937063845\t23983898469691",
                "23983911541575\t23983953860383\t23983912878883",
                "23983929587537\t9223372036854775807\t23983931242575",
            )
        val parsed = SurfaceFlingerLatencyParser.parse(realCapture, nowNanos = 23983960000000L)!!
        assertTrue(parsed.layerMatched)
        assertEquals(8, parsed.frameCount)
        assertEquals(60f, parsed.fps!!, 1.0f)
    }

    @Test
    fun handlesIdleBuffersStaleTimestampsBurstsDuplicatesAndUnmatchedLayers() {
        // Unmatched layer returns only the refresh period line.
        val unmatched = SurfaceFlingerLatencyParser.parse(listOf("16666666"))!!
        assertFalse(unmatched.layerMatched)
        assertNull(unmatched.fps)

        // All-zero idle ring buffer -> layerMatched=true, fps=0
        val idleZeros = listOf("16666666", "0\t0\t0", "0\t0\t0", "0\t0\t0")
        val zeroRes = SurfaceFlingerLatencyParser.parse(idleZeros, nowNanos = 5_000_000_000L)!!
        assertTrue(zeroRes.layerMatched)
        assertEquals(0f, zeroRes.fps!!, 0.01f)

        // Stale frames older than 1s -> 0 FPS
        val stale = buildLatencyFixture(16_666_666L, startNs = 1_000_000_000L, frameStepNs = 16_666_666L, count = 10)
        val staleRes = SurfaceFlingerLatencyParser.parse(stale, nowNanos = 5_000_000_000L)!!
        assertEquals(0f, staleRes.fps!!, 0.01f)

        // Idle gap > 500ms followed by fresh 60Hz burst -> computes only trailing burst FPS
        val burstLines =
            listOf(
                "16666666",
                "999000000\t1000000000\t999500000",
                "1015000000\t1016666666\t1015500000",
                "1799000000\t1800000000\t1799500000",
                "1816000000\t1816666666\t1816200000",
                "1833000000\t1833333333\t1833100000",
            )
        val burstRes = SurfaceFlingerLatencyParser.parse(burstLines, nowNanos = 1_850_000_000L)!!
        assertEquals(3, burstRes.frameCount)
        assertEquals(60f, burstRes.fps!!, 0.2f)

        // Duplicate timestamps must never divide by zero
        val duplicates =
            listOf(
                "16666666",
                "1000000000\t2000000000\t1500000000",
                "1000000000\t2000000000\t1500000000",
            )
        val dupRes = SurfaceFlingerLatencyParser.parse(duplicates, nowNanos = 2_010_000_000L)!!
        assertEquals(0f, dupRes.fps!!, 0.01f)

        assertNull(SurfaceFlingerLatencyParser.parse(emptyList()))
        assertNull(SurfaceFlingerLatencyParser.parse(listOf("not-a-number")))
    }

    @Test
    fun selectsSurfaceFlingerLayerAcrossAndroid12To15FormatsAndExcludesOwnOverlay() {
        val focusOutput =
            listOf(
                "  mCurrentFocus=Window{a111331 u0 com.example.game/.GameActivity}",
            )
        assertEquals(
            "com.example.game/com.example.game.GameActivity",
            SurfaceFlingerLayerSelector.extractFocusedWindowToken(focusOutput),
        )
        assertEquals(
            "com.example.fallback/com.example.fallback.HomeActivity",
            SurfaceFlingerLayerSelector.extractFocusedWindowToken(
                listOf(
                    "  mCurrentFocus=null",
                    "  mFocusedApp=ActivityRecord{123 u0 com.example.fallback/.HomeActivity t1}",
                ),
            ),
        )
        assertNull(SurfaceFlingerLayerSelector.normalizeLayerName("com.example/Main\n#1"))

        val sfList =
            listOf(
                "com.android.systemui/StatusBar#10",
                "com.example.other/com.example.other.MainActivity#12",
                "RequestedLayerState{StatusBar\$_2627#98 parentId=89}",
                "RequestedLayerState{PrismKitOverlay#1400 parentId=35}",
                "RequestedLayerState{com.example.game/com.example.game.GameActivity#1327 parentId=1319}",
                "RequestedLayerState{com.example.game/com.example.game.GameActivity\$_29019#1328 parentId=1327}",
                "RequestedLayerState{1593e64 ActivityRecordInputSink com.example.game/.GameActivity#1325 parentId=1319 z=-2147483648}",
            )

        val selected =
            SurfaceFlingerLayerSelector.selectCandidateLayers(
                listLines = sfList,
                focusedWindowToken = "com.example.game/com.example.game.GameActivity",
            )
        assertEquals(
            "com.example.game/com.example.game.GameActivity\$_29019#1328",
            selected.first(),
        )
        assertFalse(selected.any { "PrismKitOverlay" in it })
        assertFalse(selected.any { "StatusBar" in it })
        assertFalse(selected.any { "ActivityRecordInputSink" in it })
    }

    @Test
    fun shizukuCollectorHandlesSelinuxThermalAndCpuFreqDenialsGracefullyWithoutFakingZeroTemp() =
        runTest {
            var callIndex = 0
            val collector =
                ShizukuMetricsCollector(
                    sampleProvider = { _ ->
                        callIndex++
                        val stat =
                            if (callIndex == 1) {
                                "cpu 100 0 0 900 0 0 0 0"
                            } else {
                                "cpu 130 0 10 960 0 0 0 0"
                            }
                        Result.success(
                            RawSystemMetricsSnapshot(
                                procStat = stat,
                                cpuFreqKhzSamples = emptyList(),
                                thermalZoneSamples = emptyList(),
                                thermalServiceOutput = null,
                                resolvedSurfaceLayer = "com.example.app/Main\$_100#1",
                                surfaceLatencyLines =
                                    buildLatencyFixture(
                                        periodNs = 16_666_666L,
                                        startNs = 10_000_000_000L,
                                        frameStepNs = 16_666_667L,
                                        count = 16,
                                    ),
                                sampleTimeNanos = 10_260_000_000L,
                                warnings =
                                    listOf(
                                        OverlayMetricWarnings.CPU_FREQ_DENIED,
                                        OverlayMetricWarnings.THERMAL_DENIED,
                                    ),
                            ),
                        )
                    },
                )

            val first = collector.sample()
            assertEquals(PrivilegeMode.SHIZUKU, first.source)
            assertNull(first.cpuUsagePercent)
            assertNull(first.cpuFreqMhz)
            assertNull(first.tempCelsius)
            assertEquals(60f, first.fps!!, 0.2f)
            assertTrue(OverlayMetricWarnings.THERMAL_DENIED in first.warnings)
            assertTrue(OverlayMetricWarnings.CPU_FREQ_DENIED in first.warnings)

            val second = collector.sample()
            assertEquals(40f, second.cpuUsagePercent!!, 0.1f)
            assertNull(second.tempCelsius)
            assertEquals(60f, second.fps!!, 0.2f)
        }

    @Test
    fun shizukuCollectorRefreshesLayerHintEveryTwoSecondsWithoutLosingCache() =
        runTest {
            var nowMs = 1_000L
            val seenHints = mutableListOf<String?>()
            val collector =
                ShizukuMetricsCollector(
                    sampleProvider = { hint ->
                        seenHints += hint
                        Result.success(
                            RawSystemMetricsSnapshot(
                                procStat = "cpu 100 0 0 900 0 0 0 0",
                                resolvedSurfaceLayer = "com.example.app/Main\$_100#1",
                                surfaceLatencyLines =
                                    buildLatencyFixture(
                                        periodNs = 16_666_666L,
                                        startNs = 10_000_000_000L,
                                        frameStepNs = 16_666_667L,
                                        count = 16,
                                    ),
                                sampleTimeNanos = 10_260_000_000L,
                            ),
                        )
                    },
                    elapsedRealtimeProvider = { nowMs },
                )

            collector.sample()
            nowMs = 1_500L
            collector.sample()
            nowMs = 3_100L // >2s since first discovery -> triggers rediscovery (null)
            collector.sample()
            nowMs = 3_600L // within 2s of rediscovery -> must reuse cached layer again
            collector.sample()

            assertEquals(
                listOf(
                    null,
                    "com.example.app/Main\$_100#1",
                    null,
                    "com.example.app/Main\$_100#1",
                ),
                seenHints,
            )
        }

    private fun buildLatencyFixture(
        periodNs: Long,
        startNs: Long,
        frameStepNs: Long,
        count: Int,
    ): List<String> {
        val lines = mutableListOf(periodNs.toString())
        for (i in 0 until count) {
            val present = startNs + i * frameStepNs
            val desired = present - 8_000_000L
            val ready = present - 4_000_000L
            lines += "$desired\t$present\t$ready"
        }
        return lines
    }
}
