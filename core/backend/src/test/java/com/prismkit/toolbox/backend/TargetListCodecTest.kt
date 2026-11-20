package com.prismkit.toolbox.backend

import com.prismkit.toolbox.model.TargetEntry
import com.prismkit.toolbox.model.TargetMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TargetListCodecTest {
    @Test
    fun parsesAutoLeafAndGenerateModesIgnoringCommentsAndDuplicates() {
        val raw =
            """
            # Header comment
            com.google.android.gms # Play Services
            com.android.vending?
            com.example.bank! # force leaf-cert generation

            # Duplicate should update mode while preserving first position
            com.example.bank?
            """.trimIndent()

        val parsed = TargetListCodec.parse(raw)

        assertEquals(
            listOf(
                TargetEntry("com.google.android.gms", TargetMode.AUTO),
                TargetEntry("com.android.vending", TargetMode.LEAF),
                TargetEntry("com.example.bank", TargetMode.LEAF),
            ),
            parsed,
        )
    }

    @Test
    fun formatPreservesCommentsBlankLinesOrderAndAppendsNewTargets() {
        val existing =
            """
            # Core Google apps
            com.google.android.gms # GMS inline comment
            com.android.vending?

            # Removed package below
            com.removed.app!
            com.keep.me!
            """.trimIndent() + "\n"

        val updated =
            listOf(
                TargetEntry("com.google.android.gms", TargetMode.GENERATE),
                TargetEntry("com.android.vending", TargetMode.AUTO),
                TargetEntry("com.keep.me", TargetMode.LEAF),
                TargetEntry("com.new.wallet", TargetMode.AUTO),
            )

        val formatted = TargetListCodec.format(updated, existingRaw = existing)

        val expected =
            """
            # Core Google apps
            com.google.android.gms! # GMS inline comment
            com.android.vending

            # Removed package below
            com.keep.me?
            com.new.wallet
            """.trimIndent() + "\n"

        assertEquals(expected, formatted)
        assertEquals(updated, TargetListCodec.parse(formatted))
    }

    @Test
    fun validatesPackageNamesAndRejectsInjectionOrMalformedPackages() {
        assertTrue(TargetListCodec.isValidPackageName("com.google.android.gms"))
        assertTrue(TargetListCodec.isValidPackageName("io.github.vvb2060.keyattestation"))

        assertFalse(TargetListCodec.isValidPackageName(""))
        assertFalse(TargetListCodec.isValidPackageName("singleword"))
        assertFalse(TargetListCodec.isValidPackageName("com.bad;rm -rf /"))
        assertFalse(TargetListCodec.isValidPackageName("com.bad..pkg"))
        assertFalse(TargetListCodec.isValidPackageName("com.example.app!"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun formatThrowsOnInvalidPackageName() {
        TargetListCodec.format(listOf(TargetEntry("not_a_package", TargetMode.AUTO)))
    }
}
