package com.prismkit.toolbox.feature.spoof

import com.prismkit.toolbox.model.SpoofValidation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpoofPropKeyValidatorTest {
    @Test
    fun acceptsUppercaseAlphanumericAndUnderscoreKeys() {
        assertTrue(SpoofPropKeyValidator.validateKey("MODEL").isSuccess)
        assertTrue(SpoofPropKeyValidator.validateKey("DEVICE_INITIAL_SDK_INT").isSuccess)
        assertTrue(SpoofPropKeyValidator.validateKey("  BRAND_1  ").isSuccess)
        assertEquals("BRAND_1", SpoofPropKeyValidator.validateKey("  BRAND_1  ").getOrThrow())
    }

    @Test
    fun rejectsLowercaseSpacesDotsSpecialCharsBlankAndOverlongKeys() {
        assertTrue(SpoofPropKeyValidator.validateKey("").isFailure)
        assertTrue(SpoofPropKeyValidator.validateKey("   ").isFailure)
        assertTrue(SpoofPropKeyValidator.validateKey("model").isFailure)
        assertTrue(SpoofPropKeyValidator.validateKey("RO.PRODUCT.MODEL").isFailure)
        assertTrue(SpoofPropKeyValidator.validateKey("BAD KEY").isFailure)
        assertTrue(SpoofPropKeyValidator.validateKey("BAD-KEY").isFailure)
        assertTrue(SpoofPropKeyValidator.validateKey("A".repeat(65)).isFailure)
    }

    @Test
    fun parsesFormatsJsonAndRejectsNullOrNestedPayloads() {
        val initial = mapOf("MODEL" to "Pixel 9 Pro XL", "MANUFACTURER" to "Google", "SDK_INT" to "35")
        val json = SpoofPropKeyValidator.formatPropsJson(initial)
        val parsed = SpoofPropKeyValidator.parsePropsJson(json).getOrThrow()
        assertEquals(initial, parsed)

        assertTrue(SpoofPropKeyValidator.parsePropsJson("{}").getOrThrow().isEmpty())
        assertTrue(SpoofPropKeyValidator.parsePropsJson("[]").isFailure)
        assertTrue(SpoofPropKeyValidator.parsePropsJson("""{"MODEL": null}""").isFailure)
        assertTrue(SpoofPropKeyValidator.parsePropsJson("""{"MODEL": {"nested": 1}}""").isFailure)
        assertTrue(SpoofPropKeyValidator.parsePropsJson("""{"lowercase": "val"}""").isFailure)
    }

    @Test
    fun systemPropValidationEnforcesWhitelistAnd91ByteLimit() {
        assertTrue(SpoofValidation.isValidSystemPropKey("debug.sf.latch_unsignaled"))
        assertTrue(SpoofValidation.isValidSystemPropKey("persist.sys.prism-test_1"))
        assertFalse(SpoofValidation.isValidSystemPropKey(".leading.dot"))
        assertFalse(SpoofValidation.isValidSystemPropKey("trailing.dot."))
        assertFalse(SpoofValidation.isValidSystemPropKey("double..dot"))
        assertFalse(SpoofValidation.isValidSystemPropKey("bad;cmd"))
        assertFalse(SpoofValidation.isValidSystemPropKey("-x"))
        assertFalse(SpoofValidation.isValidSystemPropKey("--help"))
        assertFalse(SpoofValidation.isValidSystemPropKey("a".repeat(93)))

        assertTrue(SpoofValidation.isValidSystemPropValue("a".repeat(91)))
        assertFalse(SpoofValidation.isValidSystemPropValue("a".repeat(92)))
        assertFalse(SpoofValidation.isValidSystemPropValue("line1\nline2"))
        assertFalse(SpoofValidation.isValidSystemPropValue("bad\u0000val"))
    }
}
