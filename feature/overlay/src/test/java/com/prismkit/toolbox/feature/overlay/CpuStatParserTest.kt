package com.prismkit.toolbox.feature.overlay

import com.prismkit.toolbox.feature.overlay.metrics.CpuFreqParser
import com.prismkit.toolbox.feature.overlay.metrics.CpuStatParser
import com.prismkit.toolbox.feature.overlay.metrics.CpuStatSnapshot
import com.prismkit.toolbox.feature.overlay.metrics.ThermalParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CpuStatParserTest {
    private val realDeviceProcStat =
        """
        cpu  369806 89454 246211 18157553 9071 0 44940 0 0 0
        cpu0 42763 22492 38475 2222434 1265 0 13674 0 0 0
        cpu1 32434 8573 24142 2284504 714 0 14971 0 0 0
        cpu2 30195 7401 24228 2289183 652 0 15093 0 0 0
        cpu3 19321 1520 22133 2321428 293 0 873 0 0 0
        intr 123456 0 0
        """.trimIndent()

    @Test
    fun parsesAggregateAndPerCoreFromRealProcStat() {
        val agg = CpuStatParser.parseAggregate(realDeviceProcStat)!!
        assertEquals(369806L + 89454L + 246211L + 44940L, agg.active)
        assertEquals(18157553L + 9071L, agg.idle)
        assertEquals(agg.active + agg.idle, agg.total)

        val cores = CpuStatParser.parsePerCore(realDeviceProcStat)
        assertEquals(4, cores.size)
        assertEquals(2222434L + 1265L, cores[0]?.idle)
        assertEquals(2321428L + 293L, cores[3]?.idle)
    }

    @Test
    fun calculatesExactPercentagesForZero2550And100PercentDeltas() {
        val t0 = CpuStatParser.parseAggregate("cpu 100 0 0 900 0 0 0 0 0 0")!!

        // 0% busy: +100 idle
        val tZero = CpuStatParser.parseAggregate("cpu 100 0 0 1000 0 0 0 0 0 0")!!
        assertEquals(0f, CpuStatParser.calculateUsagePercent(t0, tZero)!!, 0.01f)

        // 25% busy: +25 active, +75 idle
        val t25 = CpuStatParser.parseAggregate("cpu 120 0 5 975 0 0 0 0 0 0")!!
        assertEquals(25f, CpuStatParser.calculateUsagePercent(t0, t25)!!, 0.01f)

        // 50% busy: +50 active, +50 idle
        val t50 = CpuStatParser.parseAggregate("cpu 150 0 0 950 0 0 0 0 0 0")!!
        assertEquals(50f, CpuStatParser.calculateUsagePercent(t0, t50)!!, 0.01f)

        // 100% busy: +100 active, +0 idle
        val t100 = CpuStatParser.parseAggregate("cpu 200 0 0 900 0 0 0 0 0 0")!!
        assertEquals(100f, CpuStatParser.calculateUsagePercent(t0, t100)!!, 0.01f)
    }

    @Test
    fun handlesIdenticalSnapshotsCounterRollbackAndIowaitDip() {
        val snap = CpuStatSnapshot(active = 500L, idle = 1500L, total = 2000L)
        assertNull(CpuStatParser.calculateUsagePercent(snap, snap))

        val rolledBack = CpuStatSnapshot(active = 400L, idle = 1400L, total = 1800L)
        assertNull(CpuStatParser.calculateUsagePercent(snap, rolledBack))

        // iowait decreases slightly while total increases -> idleDelta negative, clamped safely to 100%
        val iowaitDip = CpuStatSnapshot(active = 700L, idle = 1480L, total = 2180L)
        val pct = CpuStatParser.calculateUsagePercent(snap, iowaitDip)!!
        assertTrue(pct in 0f..100f)
        assertEquals(100f, pct, 0.01f)
    }

    @Test
    fun supportsFourColumnProcStatAndIgnoresGuestDoubleCounting() {
        val fourColPrev = CpuStatParser.parseAggregate("cpu 100 0 50 850")!!
        val fourColCurr = CpuStatParser.parseAggregate("cpu 150 0 50 900")!!
        assertEquals(50f, CpuStatParser.calculateUsagePercent(fourColPrev, fourColCurr)!!, 0.01f)

        // Guest and guest_nice (cols 9 & 10) must NOT inflate total beyond user+nice+...
        val tenCol = CpuStatParser.parseAggregate("cpu 100 20 30 800 10 5 5 0 999 888")!!
        assertEquals(100L + 20L + 30L + 5L + 5L, tenCol.active)
        assertEquals(800L + 10L, tenCol.idle)
    }

    @Test
    fun rejectsMalformedOrNegativeProcStatAndHandlesLargeTotals() {
        assertNull(CpuStatParser.parseAggregate("cpu 100 0 0"))
        assertNull(CpuStatParser.parseAggregate("cpu -5 0 0 100"))
        assertNull(CpuStatParser.parseAggregate("cpu abc 0 0 100"))
        assertNull(CpuStatParser.parseAggregate("intr 1 2 3"))

        val bigPrev = CpuStatParser.parseAggregate("cpu 100000000000 0 0 300000000000 0 0 0 0")!!
        val bigCurr = CpuStatParser.parseAggregate("cpu 100000001000 0 0 300000001000 0 0 0 0")!!
        assertEquals(50f, CpuStatParser.calculateUsagePercent(bigPrev, bigCurr)!!, 0.01f)
    }

    @Test
    fun parsesCpuFrequenciesAndRejectsInvalidSamples() {
        assertNull(CpuFreqParser.parseMaxMhz(emptyList()))
        assertNull(CpuFreqParser.parseMaxMhz(listOf("0", "-1000", "Permission denied")))
        assertEquals(2314, CpuFreqParser.parseMaxMhz(listOf("1053000", "2314000", "1664000")))
    }

    @Test
    fun normalizesThermalZonesAndThermalServiceOutput() {
        assertEquals(38.2f, ThermalParser.normalizeTempCelsius(38200.0)!!, 0.01f)
        assertEquals(38.2f, ThermalParser.normalizeTempCelsius(382.0)!!, 0.01f)
        assertEquals(38.2f, ThermalParser.normalizeTempCelsius(38.2)!!, 0.01f)
        assertNull(ThermalParser.normalizeTempCelsius(0.0))
        assertNull(ThermalParser.normalizeTempCelsius(-273.0))
        assertNull(ThermalParser.normalizeTempCelsius(150.0))
        assertNull(ThermalParser.normalizeTempCelsius(180000.0))
        assertNull(ThermalParser.normalizeTempCelsius(Double.NaN))

        val sysfs =
            listOf(
                "battery" to "33200",
                "skin" to "34700",
                "cpu-0-0" to "44500",
                "broken" to "0",
            )
        assertEquals(44.5f, ThermalParser.parseSysfsThermalZones(sysfs)!!, 0.01f)

        val dumpsysThermalService =
            """
            Current temperatures from HAL:
            	Temperature{mValue=33.2, mType=2, mName=BAT, mStatus=0}
            	Temperature{mValue=38.2, mType=0, mName=AP, mStatus=0}
            	Temperature{mValue=34.7, mType=3, mName=SKIN, mStatus=0}
            """.trimIndent()
        assertEquals(38.2f, ThermalParser.parseThermalServiceOutput(dumpsysThermalService)!!, 0.01f)
    }
}
