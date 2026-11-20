package com.prismkit.toolbox.backend

import com.prismkit.toolbox.model.SecurityPatchConfig
import com.prismkit.toolbox.model.SecurityPatchSource
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SecurityPatchValidatorTest {
    @Test
    fun validatesStrictYyyyMmDdDatesIncludingLeapYears() {
        assertTrue(SecurityPatchValidator.isValidYyyyMmDd("20240229"))
        assertTrue(SecurityPatchValidator.isValidYyyyMmDd("20250505"))
        assertTrue(SecurityPatchValidator.isValidYyyyMmDd("20261121"))

        assertFalse(SecurityPatchValidator.isValidYyyyMmDd("20250229")) // non-leap year
        assertFalse(SecurityPatchValidator.isValidYyyyMmDd("20251301")) // invalid month
        assertFalse(SecurityPatchValidator.isValidYyyyMmDd("20250431")) // April has 30 days
        assertFalse(SecurityPatchValidator.isValidYyyyMmDd("19691231")) // out of bounds
        assertFalse(SecurityPatchValidator.isValidYyyyMmDd("2025-05-05")) // dashed not compact yyyyMMdd
    }

    @Test
    fun normalizesPifPatchAndTodayFromClock() {
        assertEquals("20250505", SecurityPatchValidator.normalizeFromPif("2025-05-05").getOrThrow())
        assertEquals("20250505", SecurityPatchValidator.normalizeFromPif("20250505").getOrThrow())
        assertTrue(SecurityPatchValidator.normalizeFromPif("2025-02-29").isFailure)
        assertTrue(SecurityPatchValidator.normalizeFromPif("").isFailure)

        val fixedClock = Clock.fixed(Instant.parse("2026-11-21T03:00:00Z"), ZoneOffset.UTC)
        assertEquals("20261121", SecurityPatchValidator.todayYyyyMmDd(fixedClock))
    }

    @Test
    fun parsesAndFormatsPartitionOverridesAndTokensRoundTrip() {
        val raw =
            """
            # TrickyStore security patch overrides
            all=2025-05-05
            system=prop
            boot=20250401
            vendor=no
            """.trimIndent()

        val parsed = SecurityPatchValidator.parse(raw).getOrThrow()
        assertEquals(
            SecurityPatchConfig(
                all = "20250505",
                system = "prop",
                boot = "20250401",
                vendor = "no",
                source = SecurityPatchSource.MANUAL,
            ),
            parsed,
        )

        val formatted = SecurityPatchValidator.format(parsed).getOrThrow()
        assertEquals(
            "all=20250505\nsystem=prop\nboot=20250401\nvendor=no\n",
            formatted,
        )
        assertEquals(parsed, SecurityPatchValidator.parse(formatted).getOrThrow())
    }

    @Test
    fun handlesBareSingleLineAndEmptyConfigs() {
        assertEquals(SecurityPatchConfig(), SecurityPatchValidator.parse("").getOrThrow())
        assertEquals("", SecurityPatchValidator.format(SecurityPatchConfig()).getOrThrow())

        val bare = SecurityPatchValidator.parse("20251005\n").getOrThrow()
        assertEquals("20251005", bare.all)

        assertTrue(SecurityPatchValidator.parse("unknown=20250505").isFailure)
        assertTrue(SecurityPatchValidator.parse("all=20251399").isFailure)
    }
}
