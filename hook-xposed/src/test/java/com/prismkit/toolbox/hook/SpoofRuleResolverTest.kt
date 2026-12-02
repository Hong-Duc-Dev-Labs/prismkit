package com.prismkit.toolbox.hook

import com.prismkit.toolbox.model.AppSpoofProfile
import com.prismkit.toolbox.model.FeatureFlags
import com.prismkit.toolbox.model.PerAppSpoofConfig
import com.prismkit.toolbox.model.SpoofPrefsContract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpoofRuleResolverTest {
    @Test
    fun selfPackageIsAlwaysExcludedEvenWithDisableSecureFlagAndPerAppProfile() {
        val flags =
            FeatureFlags(
                spoofGooglePhotos = true,
                spoofPixelApps = true,
                disableSecureFlag = true,
            )
        val perApp =
            PerAppSpoofConfig(
                profiles =
                    listOf(
                        AppSpoofProfile(
                            packageName = SpoofPrefsContract.MODULE_PACKAGE_NAME,
                            enabled = true,
                            props = mapOf("MODEL" to "EvilOverride"),
                        ),
                    ),
            )

        val plan = SpoofRuleResolver.resolve(SpoofPrefsContract.MODULE_PACKAGE_NAME, flags, perApp)
        assertTrue(plan.isEmpty)
        assertFalse(plan.disableSecureFlag)
        assertTrue(plan.buildFields.isEmpty())
    }

    @Test
    fun googlePhotosRuleAppliesPixelXlPropsAndDisablesModernPixelFeatures() {
        val plan =
            SpoofRuleResolver.resolve(
                packageName = "com.google.android.apps.photos",
                flags = FeatureFlags(spoofGooglePhotos = true),
                perAppConfig = PerAppSpoofConfig(),
            )

        assertEquals("Pixel XL", plan.buildFields["MODEL"])
        assertEquals("marlin", plan.buildFields["DEVICE"])
        assertEquals("marlin", plan.buildFields["BOARD"])
        assertEquals("Google", plan.buildFields["MANUFACTURER"])
        assertEquals("Pixel XL", plan.systemProperties["ro.product.model"])
        assertTrue("com.google.android.apps.photos.NEXUS_PRELOAD" in plan.forceEnableFeatures)
        assertTrue("com.google.android.apps.photos.nexus_preload" in plan.forceEnableFeatures)
        assertTrue("com.google.android.feature.PIXEL_EXPERIENCE" in plan.forceEnableFeatures)
        assertTrue("com.google.android.feature.GOOGLE_EXPERIENCE" in plan.forceEnableFeatures)
        assertFalse("com.google.android.feature.PIXEL_EXPERIENCE" in plan.forceDisableFeatures)
        assertFalse("com.google.android.feature.GOOGLE_EXPERIENCE" in plan.forceDisableFeatures)
        assertTrue("com.google.android.apps.photos.PIXEL_2017_PRELOAD" in plan.forceDisableFeatures)
        assertTrue("com.google.android.feature.PIXEL_2024_EXPERIENCE" in plan.forceDisableFeatures)
        assertTrue("com.google.android.feature.PIXEL_2025_EXPERIENCE" in plan.forceDisableFeatures)
        assertFalse(plan.forceEnableFeatures.any { it in plan.forceDisableFeatures })
    }

    @Test
    fun allBuiltInFeatureTogglesTargetExpectedPackages() {
        val flags =
            FeatureFlags(
                spoofPixelApps = true,
                spoofNetflix = true,
                spoofDisneyPlus = true,
                spoofMeizuMusic = true,
                spoofMessengerChatHeads = true,
                unlockTftMobileFps = true,
                spoofGameProps = true,
                disableSecureFlag = true,
            )

        val pixelPlan = SpoofRuleResolver.resolve("com.google.android.googlequicksearchbox", flags, PerAppSpoofConfig())
        assertEquals("Pixel 9 Pro XL", pixelPlan.buildFields["MODEL"])
        assertTrue("com.google.android.feature.PIXEL_2024_EXPERIENCE" in pixelPlan.forceEnableFeatures)

        val netflixPlan = SpoofRuleResolver.resolve("com.netflix.mediaclient", flags, PerAppSpoofConfig())
        assertEquals("24030PN60G", netflixPlan.buildFields["MODEL"])

        val disneyPlan = SpoofRuleResolver.resolve("com.disney.disneyplus", flags, PerAppSpoofConfig())
        assertEquals("SM-S928B", disneyPlan.buildFields["MODEL"])

        val meizuPlan = SpoofRuleResolver.resolve("com.meizu.media.music", flags, PerAppSpoofConfig())
        assertEquals("Meizu", meizuPlan.buildFields["MANUFACTURER"])

        val messengerPlan = SpoofRuleResolver.resolve("com.facebook.orca", flags, PerAppSpoofConfig())
        assertEquals("Pixel 5", messengerPlan.buildFields["MODEL"])

        val tftPlan = SpoofRuleResolver.resolve("com.riotgames.league.teamfighttactics", flags, PerAppSpoofConfig())
        assertEquals("ASUS_AI2401", tftPlan.buildFields["MODEL"])

        val gamePlan = SpoofRuleResolver.resolve("com.tencent.ig", flags, PerAppSpoofConfig())
        assertEquals("ASUS_AI2401", gamePlan.buildFields["MODEL"])
        assertTrue(gamePlan.disableSecureFlag)
    }

    @Test
    fun perAppProfileOverridesBuiltInFeatureAndPopulatesVersionAndSystemProps() {
        val flags = FeatureFlags(spoofNetflix = true, disableSecureFlag = false)
        val perApp =
            PerAppSpoofConfig(
                profiles =
                    listOf(
                        AppSpoofProfile(
                            packageName = "com.netflix.mediaclient",
                            enabled = true,
                            presetName = "Custom Xperia",
                            props =
                                mapOf(
                                    "MODEL" to "XQ-EC54",
                                    "MANUFACTURER" to "Sony",
                                    "SECURITY_PATCH" to "2026-09-01",
                                    "SDK_INT" to "35",
                                    "DEVICE_INITIAL_SDK_INT" to "34",
                                ),
                            systemProps = mapOf("debug.netflix.hdr" to "1"),
                        ),
                        AppSpoofProfile(
                            packageName = "com.example.disabled",
                            enabled = false,
                            props = mapOf("MODEL" to "Ignored"),
                        ),
                    ),
            )

        val netflix = SpoofRuleResolver.resolve("com.netflix.mediaclient", flags, perApp)
        assertEquals("XQ-EC54", netflix.buildFields["MODEL"])
        assertEquals("XQ-EC54", netflix.buildFields["MODEL_FOR_ATTESTATION"])
        assertEquals("Sony", netflix.buildFields["MANUFACTURER"])
        assertEquals("Sony", netflix.buildFields["MANUFACTURER_FOR_ATTESTATION"])
        assertEquals("2026-09-01", netflix.buildVersionFields["SECURITY_PATCH"])
        assertEquals("35", netflix.buildVersionFields["SDK_INT"])
        assertEquals("34", netflix.buildVersionFields["DEVICE_INITIAL_SDK_INT"])
        assertEquals("XQ-EC54", netflix.systemProperties["ro.product.model"])
        assertEquals("2026-09-01", netflix.systemProperties["ro.build.version.security_patch"])
        assertEquals("34", netflix.systemProperties["ro.product.first_api_level"])
        assertEquals("1", netflix.systemProperties["debug.netflix.hdr"])

        val disabled = SpoofRuleResolver.resolve("com.example.disabled", flags, perApp)
        assertTrue(disabled.isEmpty)
    }

    @Test
    fun androidSystemPackageOnlyReceivesDisableSecureFlagNeverBuildOrFeatureSpoof() {
        val flags =
            FeatureFlags(
                spoofGooglePhotos = true,
                spoofPixelApps = true,
                disableSecureFlag = true,
            )
        val perApp =
            PerAppSpoofConfig(
                profiles =
                    listOf(
                        AppSpoofProfile(
                            packageName = "android",
                            enabled = true,
                            props = mapOf("MODEL" to "UnsafeOverride"),
                        ),
                    ),
            )

        val enabledPlan = SpoofRuleResolver.resolve("android", flags, perApp)
        assertTrue(enabledPlan.disableSecureFlag)
        assertFalse(enabledPlan.hasBuildOrPropSpoof)
        assertFalse(enabledPlan.hasFeatureOverrides)
        assertTrue(enabledPlan.buildFields.isEmpty())

        val disabledPlan = SpoofRuleResolver.resolve("android", flags.copy(disableSecureFlag = false), perApp)
        assertTrue(disabledPlan.isEmpty)
    }

    @Test
    fun malformedJsonFallsBackSafelyToDefaults() {
        assertEquals(FeatureFlags(), SpoofRuleResolver.decodeFeatureFlags("{not-json"))
        assertEquals(FeatureFlags(), SpoofRuleResolver.decodeFeatureFlags(null))
        assertEquals(PerAppSpoofConfig(), SpoofRuleResolver.decodePerAppConfig("[]"))
        assertEquals(PerAppSpoofConfig(), SpoofRuleResolver.decodePerAppConfig(""))
    }
}
