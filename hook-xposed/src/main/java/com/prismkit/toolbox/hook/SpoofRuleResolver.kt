package com.prismkit.toolbox.hook

import com.prismkit.toolbox.model.AppSpoofProfile
import com.prismkit.toolbox.model.BuiltInDevicePresets
import com.prismkit.toolbox.model.FeatureFlags
import com.prismkit.toolbox.model.PerAppSpoofConfig
import com.prismkit.toolbox.model.SpoofPrefsContract
import kotlinx.serialization.json.Json

/** Resolved runtime hook plan for a single target package process. */
data class ResolvedSpoofPlan(
    val packageName: String,
    val buildFields: Map<String, String> = emptyMap(),
    val buildVersionFields: Map<String, String> = emptyMap(),
    val systemProperties: Map<String, String> = emptyMap(),
    val forceEnableFeatures: Set<String> = emptySet(),
    val forceDisableFeatures: Set<String> = emptySet(),
    val disableSecureFlag: Boolean = false,
) {
    val hasBuildOrPropSpoof: Boolean
        get() = buildFields.isNotEmpty() || buildVersionFields.isNotEmpty() || systemProperties.isNotEmpty()

    val hasFeatureOverrides: Boolean
        get() = forceEnableFeatures.isNotEmpty() || forceDisableFeatures.isNotEmpty()

    val isEmpty: Boolean
        get() = !hasBuildOrPropSpoof && !hasFeatureOverrides && !disableSecureFlag
}

/**
 * Pure Kotlin resolver computing effective Build fields, `Build.VERSION` fields, `SystemProperties`,
 * feature flags, and `FLAG_SECURE` removal for any hooked package name.
 */
object SpoofRuleResolver {
    private val LENIENT_JSON =
        Json {
            ignoreUnknownKeys = true
            isLenient = true
            coerceInputValues = true
        }

    private const val PHOTOS_PACKAGE = "com.google.android.apps.photos"
    private const val NETFLIX_PACKAGE = "com.netflix.mediaclient"
    private const val MESSENGER_PACKAGE = "com.facebook.orca"

    private val PIXEL_APPS_PACKAGES =
        setOf(
            "com.google.android.googlequicksearchbox",
            "com.google.android.as",
            "com.google.android.as.oss",
            "com.google.android.dialer",
            "com.google.android.apps.nexuslauncher",
            "com.google.android.apps.recorder",
            "com.google.android.apps.wallpaper",
            "com.google.android.apps.emojiwallpaper",
            "com.google.android.apps.aiwallpapers",
            "com.google.android.apps.turbo",
            "com.google.android.apps.wellbeing",
            "com.google.android.apps.messaging",
            "com.google.android.apps.pixel.agent",
            "com.google.android.apps.weather",
            "com.google.android.GoogleCamera",
        )

    private val DISNEY_PLUS_PACKAGES =
        setOf(
            "com.disney.disneyplus",
            "in.startv.hotstar",
        )

    private val MEIZU_MUSIC_PACKAGES =
        setOf(
            "com.meizu.media.music",
            "com.meizu.flyme.music",
        )

    private val TFT_MOBILE_PACKAGES =
        setOf(
            "com.riotgames.league.teamfighttactics",
            "com.riotgames.league.teamfighttacticsvn",
            "com.riotgames.league.teamfighttacticstw",
        )

    private val GAME_FPS_PACKAGES =
        setOf(
            "com.tencent.ig",
            "com.pubg.imobile",
            "com.pubg.krmobile",
            "com.vng.pubgmobile",
            "com.activision.callofduty.shooter",
            "com.garena.game.codm",
            "com.miHoYo.GenshinImpact",
            "com.HoYoverse.hkrpgoversea",
            "com.mobile.legends",
            "com.dts.freefireth",
            "com.dts.freefiremax",
            "com.epicgames.fortnite",
            "com.riotgames.league.wildrift",
        )

    private val BASE_PIXEL_FEATURES =
        setOf(
            "com.google.android.feature.PIXEL_EXPERIENCE",
            "com.google.android.feature.GOOGLE_EXPERIENCE",
        )

    private val MODERN_PIXEL_EXPERIENCE_FEATURES =
        setOf(
            "com.google.android.feature.PIXEL_2017_EXPERIENCE",
            "com.google.android.feature.PIXEL_2018_EXPERIENCE",
            "com.google.android.feature.PIXEL_2019_EXPERIENCE",
            "com.google.android.feature.PIXEL_2019_MIDYEAR_EXPERIENCE",
            "com.google.android.feature.PIXEL_2020_EXPERIENCE",
            "com.google.android.feature.PIXEL_2020_MIDYEAR_EXPERIENCE",
            "com.google.android.feature.PIXEL_2021_EXPERIENCE",
            "com.google.android.feature.PIXEL_2021_MIDYEAR_EXPERIENCE",
            "com.google.android.feature.PIXEL_2022_EXPERIENCE",
            "com.google.android.feature.PIXEL_2022_MIDYEAR_EXPERIENCE",
            "com.google.android.feature.PIXEL_2023_EXPERIENCE",
            "com.google.android.feature.PIXEL_2023_MIDYEAR_EXPERIENCE",
            "com.google.android.feature.PIXEL_2024_EXPERIENCE",
            "com.google.android.feature.PIXEL_2024_MIDYEAR_EXPERIENCE",
            "com.google.android.feature.PIXEL_2025_EXPERIENCE",
            "com.google.android.feature.PIXEL_2025_MIDYEAR_EXPERIENCE",
            "com.google.android.feature.PIXEL_2026_EXPERIENCE",
            "com.google.android.feature.PIXEL_2026_MIDYEAR_EXPERIENCE",
            "com.google.android.feature.PIXEL_2027_MIDYEAR_EXPERIENCE",
        )

    private val PIXEL_XL_PHOTOS_ENABLE_FEATURES =
        BASE_PIXEL_FEATURES +
            setOf(
                "com.google.android.apps.photos.NEXUS_PRELOAD",
                "com.google.android.apps.photos.nexus_preload",
                "com.google.android.apps.photos.PIXEL_PRELOAD",
                "com.google.android.apps.photos.PIXEL_2016_PRELOAD",
            )

    private val PIXEL_EXPERIENCE_FEATURES =
        BASE_PIXEL_FEATURES + MODERN_PIXEL_EXPERIENCE_FEATURES

    private val PIXEL_XL_PHOTOS_DISABLE_FEATURES =
        MODERN_PIXEL_EXPERIENCE_FEATURES +
            setOf(
                "com.google.android.apps.photos.PIXEL_2017_PRELOAD",
                "com.google.android.apps.photos.PIXEL_2018_PRELOAD",
                "com.google.android.apps.photos.PIXEL_2018_MIDYEAR_PRELOAD",
                "com.google.android.apps.photos.PIXEL_2019_PRELOAD",
                "com.google.android.apps.photos.PIXEL_2019_MIDYEAR_PRELOAD",
                "com.google.android.apps.photos.PIXEL_2020_MIDYEAR_PRELOAD",
                "com.google.android.apps.photos.PIXEL_2021_MIDYEAR_PRELOAD",
            )

    private val BUILD_FIELD_KEYS =
        setOf(
            "BRAND",
            "BRAND_FOR_ATTESTATION",
            "MANUFACTURER",
            "MANUFACTURER_FOR_ATTESTATION",
            "MODEL",
            "MODEL_FOR_ATTESTATION",
            "DEVICE",
            "DEVICE_FOR_ATTESTATION",
            "PRODUCT",
            "PRODUCT_FOR_ATTESTATION",
            "FINGERPRINT",
            "HARDWARE",
            "BOARD",
            "ID",
            "TAGS",
            "TYPE",
            "DISPLAY",
            "HOST",
            "USER",
            "BOOTLOADER",
            "SOC_MANUFACTURER",
            "SOC_MODEL",
        )

    private val ATTESTATION_MIRROR_KEYS =
        mapOf(
            "BRAND" to "BRAND_FOR_ATTESTATION",
            "MANUFACTURER" to "MANUFACTURER_FOR_ATTESTATION",
            "MODEL" to "MODEL_FOR_ATTESTATION",
            "DEVICE" to "DEVICE_FOR_ATTESTATION",
            "PRODUCT" to "PRODUCT_FOR_ATTESTATION",
        )

    private val BUILD_VERSION_FIELD_KEYS =
        setOf(
            "SECURITY_PATCH",
            "RELEASE",
            "RELEASE_OR_CODENAME",
            "RELEASE_OR_PREVIEW_DISPLAY",
            "INCREMENTAL",
            "CODENAME",
            "SDK_INT",
            "DEVICE_INITIAL_SDK_INT",
        )

    private val BUILD_TO_SYSPROP_KEYS: Map<String, List<String>> =
        mapOf(
            "BRAND" to
                listOf(
                    "ro.product.brand",
                    "ro.product.system.brand",
                    "ro.product.system_ext.brand",
                    "ro.product.vendor.brand",
                    "ro.product.product.brand",
                    "ro.product.odm.brand",
                ),
            "MANUFACTURER" to
                listOf(
                    "ro.product.manufacturer",
                    "ro.product.system.manufacturer",
                    "ro.product.system_ext.manufacturer",
                    "ro.product.vendor.manufacturer",
                    "ro.product.product.manufacturer",
                    "ro.product.odm.manufacturer",
                ),
            "MODEL" to
                listOf(
                    "ro.product.model",
                    "ro.product.system.model",
                    "ro.product.system_ext.model",
                    "ro.product.vendor.model",
                    "ro.product.product.model",
                    "ro.product.odm.model",
                ),
            "DEVICE" to
                listOf(
                    "ro.product.device",
                    "ro.product.system.device",
                    "ro.product.system_ext.device",
                    "ro.product.vendor.device",
                    "ro.product.product.device",
                    "ro.product.odm.device",
                ),
            "PRODUCT" to
                listOf(
                    "ro.product.name",
                    "ro.product.system.name",
                    "ro.product.system_ext.name",
                    "ro.product.vendor.name",
                    "ro.product.product.name",
                    "ro.product.odm.name",
                    "ro.build.product",
                ),
            "FINGERPRINT" to
                listOf(
                    "ro.build.fingerprint",
                    "ro.system.build.fingerprint",
                    "ro.system_ext.build.fingerprint",
                    "ro.vendor.build.fingerprint",
                    "ro.product.build.fingerprint",
                    "ro.odm.build.fingerprint",
                ),
            "HARDWARE" to listOf("ro.hardware"),
            "BOARD" to listOf("ro.product.board"),
            "ID" to listOf("ro.build.id"),
            "TAGS" to listOf("ro.build.tags"),
            "TYPE" to listOf("ro.build.type"),
            "DISPLAY" to listOf("ro.build.display.id"),
            "HOST" to listOf("ro.build.host"),
            "USER" to listOf("ro.build.user"),
            "SECURITY_PATCH" to listOf("ro.build.version.security_patch"),
            "RELEASE" to listOf("ro.build.version.release"),
            "INCREMENTAL" to listOf("ro.build.version.incremental"),
            "CODENAME" to listOf("ro.build.version.codename"),
            "SDK_INT" to listOf("ro.build.version.sdk"),
            "DEVICE_INITIAL_SDK_INT" to listOf("ro.product.first_api_level"),
        )

    private val BUILT_IN_PRESETS_BY_ID: Map<String, Map<String, String>> =
        BuiltInDevicePresets.all.associate { it.id to it.props }

    fun decodeFeatureFlags(rawJson: String?): FeatureFlags =
        decodeJsonOrDefault(rawJson, FeatureFlags()) {
            LENIENT_JSON.decodeFromString(FeatureFlags.serializer(), it)
        }

    fun decodePerAppConfig(rawJson: String?): PerAppSpoofConfig =
        decodeJsonOrDefault(rawJson, PerAppSpoofConfig()) {
            LENIENT_JSON.decodeFromString(PerAppSpoofConfig.serializer(), it)
        }

    private inline fun <T> decodeJsonOrDefault(
        rawJson: String?,
        default: T,
        decode: (String) -> T,
    ): T {
        if (rawJson.isNullOrBlank()) return default
        return runCatching { decode(rawJson) }.getOrDefault(default)
    }

    fun resolve(
        packageName: String,
        flags: FeatureFlags,
        perAppConfig: PerAppSpoofConfig,
    ): ResolvedSpoofPlan {
        val pkg = packageName.trim()
        if (pkg.isEmpty() || pkg == SpoofPrefsContract.MODULE_PACKAGE_NAME) {
            return ResolvedSpoofPlan(packageName = pkg)
        }
        if (pkg == "android") {
            return ResolvedSpoofPlan(
                packageName = pkg,
                disableSecureFlag = flags.disableSecureFlag,
            )
        }

        val buildFields = linkedMapOf<String, String>()
        val buildVersionFields = linkedMapOf<String, String>()
        val systemProps = linkedMapOf<String, String>()
        val enableFeatures = linkedSetOf<String>()
        val disableFeatures = linkedSetOf<String>()

        fun applyProps(props: Map<String, String>) {
            for ((rawKey, value) in props) {
                val key = rawKey.trim()
                if (key.isEmpty()) continue
                when (key) {
                    in BUILD_FIELD_KEYS -> {
                        buildFields[key] = value
                        ATTESTATION_MIRROR_KEYS[key]?.let { attKey ->
                            if (attKey !in props) {
                                buildFields[attKey] = value
                            }
                        }
                    }
                    in BUILD_VERSION_FIELD_KEYS -> buildVersionFields[key] = value
                }
                BUILD_TO_SYSPROP_KEYS[key]?.forEach { sysKey ->
                    systemProps[sysKey] = value
                }
            }
        }

        fun applyFeatureSet(
            target: MutableSet<String>,
            opposite: MutableSet<String>,
            features: Set<String>,
        ) {
            target += features
            opposite -= features
        }

        if (flags.spoofPixelApps && pkg in PIXEL_APPS_PACKAGES) {
            applyProps(BUILT_IN_PRESETS_BY_ID["pixel_9_pro_xl"].orEmpty())
            applyFeatureSet(enableFeatures, disableFeatures, PIXEL_EXPERIENCE_FEATURES)
        }

        if (flags.spoofGooglePhotos && pkg == PHOTOS_PACKAGE) {
            applyProps(BUILT_IN_PRESETS_BY_ID["pixel_xl"].orEmpty())
            applyProps(mapOf("ID" to "QP1A.191005.007.A3", "TAGS" to "release-keys", "TYPE" to "user"))
            applyFeatureSet(enableFeatures, disableFeatures, PIXEL_XL_PHOTOS_ENABLE_FEATURES)
            applyFeatureSet(disableFeatures, enableFeatures, PIXEL_XL_PHOTOS_DISABLE_FEATURES)
        }

        if (flags.spoofNetflix && pkg == NETFLIX_PACKAGE) {
            applyProps(BUILT_IN_PRESETS_BY_ID["xiaomi_14_ultra"].orEmpty())
        }

        if (flags.spoofDisneyPlus && pkg in DISNEY_PLUS_PACKAGES) {
            applyProps(BUILT_IN_PRESETS_BY_ID["galaxy_s24_ultra"].orEmpty())
        }

        if (flags.spoofMeizuMusic && pkg in MEIZU_MUSIC_PACKAGES) {
            applyProps(
                mapOf(
                    "BRAND" to "Meizu",
                    "MANUFACTURER" to "Meizu",
                    "MODEL" to "MEIZU 21 Pro",
                    "DEVICE" to "meizu21Pro",
                    "PRODUCT" to "meizu_21Pro_CN",
                ),
            )
        }

        if (flags.spoofMessengerChatHeads && pkg == MESSENGER_PACKAGE) {
            applyProps(
                mapOf(
                    "BRAND" to "google",
                    "MANUFACTURER" to "Google",
                    "MODEL" to "Pixel 5",
                    "DEVICE" to "redfin",
                    "PRODUCT" to "redfin",
                ),
            )
        }

        if (flags.unlockTftMobileFps && pkg in TFT_MOBILE_PACKAGES) {
            applyProps(BUILT_IN_PRESETS_BY_ID["rog_phone_8_pro"].orEmpty())
        }

        if (flags.spoofGameProps && pkg in GAME_FPS_PACKAGES) {
            applyProps(BUILT_IN_PRESETS_BY_ID["rog_phone_8_pro"].orEmpty())
        }

        // Per-app profile overrides win over built-in rules.
        val matchingProfile: AppSpoofProfile? =
            perAppConfig.profiles.firstOrNull { it.enabled && it.packageName == pkg }
        if (matchingProfile != null) {
            applyProps(matchingProfile.props)
            for ((sysKey, sysValue) in matchingProfile.systemProps) {
                val trimmedKey = sysKey.trim()
                if (trimmedKey.isNotEmpty()) {
                    systemProps[trimmedKey] = sysValue
                }
            }
        }

        return ResolvedSpoofPlan(
            packageName = pkg,
            buildFields = buildFields,
            buildVersionFields = buildVersionFields,
            systemProperties = systemProps,
            forceEnableFeatures = enableFeatures,
            forceDisableFeatures = disableFeatures,
            disableSecureFlag = flags.disableSecureFlag,
        )
    }
}
