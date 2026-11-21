package com.prismkit.toolbox.feature.spoof

import com.prismkit.toolbox.model.AppSpoofProfile
import com.prismkit.toolbox.model.RemoteAppPropPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppPropsAutoImportTest {
    @Test
    fun autoImportMatchesInstalledPackagesPreservesSystemPropsAndSkipsInvalidEntries() {
        val existing =
            listOf(
                AppSpoofProfile(
                    packageName = "com.custom.unrelated",
                    enabled = false,
                    presetName = "Manual",
                    props = mapOf("MODEL" to "CustomPhone"),
                ),
                AppSpoofProfile(
                    packageName = "com.tencent.ig",
                    enabled = true,
                    presetName = "Old Preset",
                    props = mapOf("MODEL" to "OldModel"),
                    systemProps = mapOf("debug.game.keep" to "1"),
                ),
            )
        val installed = setOf("com.tencent.ig", "com.netflix.mediaclient", "com.other.app")
        val remote =
            listOf(
                RemoteAppPropPreset(
                    packageName = "com.tencent.ig",
                    presetName = "ROG Phone 8 Pro",
                    props = mapOf("MODEL" to "ASUS_AI2401", "MANUFACTURER" to "asus"),
                ),
                RemoteAppPropPreset(
                    packageName = "com.netflix.mediaclient",
                    presetName = "Xiaomi 14 Ultra",
                    props = mapOf("MODEL" to "24030PN60G"),
                ),
                RemoteAppPropPreset(
                    packageName = "com.not.installed",
                    presetName = "Uninstalled",
                    props = mapOf("MODEL" to "SkipMe"),
                ),
                RemoteAppPropPreset(
                    packageName = "invalidpkg",
                    presetName = "Bad Package",
                    props = mapOf("MODEL" to "SkipMe"),
                ),
                RemoteAppPropPreset(
                    packageName = "com.other.app",
                    presetName = "Bad Key",
                    props = mapOf("bad_lower" to "SkipMe"),
                ),
            )

        val (merged, summary) = AppPropsAutoImporter.mergeAutoImport(existing, installed, remote)

        assertEquals(2, summary.matchedCount)
        assertEquals(5, summary.totalRemoteCount)
        assertEquals(listOf("com.tencent.ig", "com.netflix.mediaclient"), summary.appliedPackages)
        assertEquals(2, summary.skippedInvalidCount)

        assertEquals(3, merged.size)
        val unrelated = merged.first { it.packageName == "com.custom.unrelated" }
        assertEquals("CustomPhone", unrelated.props["MODEL"])
        assertEquals(false, unrelated.enabled)

        val pubg = merged.first { it.packageName == "com.tencent.ig" }
        assertEquals("ROG Phone 8 Pro", pubg.presetName)
        assertEquals("ASUS_AI2401", pubg.props["MODEL"])
        assertEquals(mapOf("debug.game.keep" to "1"), pubg.systemProps)

        val netflix = merged.first { it.packageName == "com.netflix.mediaclient" }
        assertTrue(netflix.enabled)
        assertEquals("24030PN60G", netflix.props["MODEL"])
    }

    @Test
    fun autoImportHandlesEmptyRemoteListWithoutModifyingProfiles() {
        val existing = listOf(AppSpoofProfile(packageName = "com.example.app", props = mapOf("MODEL" to "X")))
        val (merged, summary) = AppPropsAutoImporter.mergeAutoImport(existing, setOf("com.example.app"), emptyList())
        assertEquals(existing, merged)
        assertEquals(0, summary.matchedCount)
        assertEquals(0, summary.totalRemoteCount)
        assertEquals(0, summary.skippedInvalidCount)
    }
}
