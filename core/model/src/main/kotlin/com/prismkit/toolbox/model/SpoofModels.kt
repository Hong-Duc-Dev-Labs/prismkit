package com.prismkit.toolbox.model

import kotlinx.serialization.Serializable

/** Shared contract between the PrismKit app process and the isolated `:hook-xposed` module. */
object SpoofPrefsContract {
    const val MODULE_PACKAGE_NAME = "com.prismkit.toolbox"
    const val PREFS_NAME = "prismkit_spoof_config"
    const val PRIVATE_DRAFT_PREFS_NAME = "prismkit_spoof_draft"

    const val KEY_SCHEMA_VERSION = "schema_version"
    const val KEY_FEATURE_FLAGS_JSON = "feature_flags_json"
    const val KEY_PER_APP_PROFILES_JSON = "per_app_profiles_json"

    const val CURRENT_SCHEMA_VERSION = 1
}

/** Global Xposed feature toggles persisted into module SharedPreferences. */
@Serializable
data class FeatureFlags(
    val spoofGooglePhotos: Boolean = false,
    val spoofPixelApps: Boolean = false,
    val spoofNetflix: Boolean = false,
    val spoofDisneyPlus: Boolean = false,
    val spoofMeizuMusic: Boolean = false,
    val spoofMessengerChatHeads: Boolean = false,
    val unlockTftMobileFps: Boolean = false,
    val spoofGameProps: Boolean = false,
    val disableSecureFlag: Boolean = false,
)

/** Per-application Build / SystemProperties spoof override profile. */
@Serializable
data class AppSpoofProfile(
    val packageName: String,
    val enabled: Boolean = true,
    val presetName: String = "",
    val props: Map<String, String> = emptyMap(),
    val systemProps: Map<String, String> = emptyMap(),
)

/** Versioned envelope holding all per-app spoof profiles for fast cross-process reads. */
@Serializable
data class PerAppSpoofConfig(
    val schemaVersion: Int = SpoofPrefsContract.CURRENT_SCHEMA_VERSION,
    val profiles: List<AppSpoofProfile> = emptyList(),
)

/** Selectable sample device preset (from built-ins or cached `device-model.json`). */
@Serializable
data class DevicePreset(
    val id: String,
    val displayName: String,
    val props: Map<String, String> = emptyMap(),
)

/** Converts a cached remote device preset to a UI-selectable [DevicePreset]. */
fun RemoteDevicePreset.toDevicePreset(): DevicePreset =
    DevicePreset(
        id = id,
        displayName = displayName,
        props = props,
    )

/** Outcome summary of applying remote `app-props.json` entries to installed packages. */
@Serializable
data class AutoImportSummary(
    val matchedCount: Int,
    val totalRemoteCount: Int,
    val appliedPackages: List<String> = emptyList(),
    val skippedInvalidCount: Int = 0,
)

@Serializable
enum class SpoofBackendKind {
    XPOSED_SHARED_PREFS,
    SETTINGS_SECURE,
}

@Serializable
enum class SpoofStorageMode {
    WORLD_READABLE,
    PRIVATE_FALLBACK,
    SETTINGS_SECURE,
    UNAVAILABLE,
}

@Serializable
data class SystemTweaksState(
    val showRotationSuggestions: Boolean? = null,
    val showTouches: Boolean? = null,
)

@Serializable
data class SpoofBackendHealth(
    val backendKind: SpoofBackendKind = SpoofBackendKind.XPOSED_SHARED_PREFS,
    val hookActive: Boolean = false,
    val storageMode: SpoofStorageMode = SpoofStorageMode.UNAVAILABLE,
    val writable: Boolean = true,
    val worldReadableReady: Boolean = false,
    val frameworkName: String? = null,
    val frameworkApiVersion: Int = -1,
    val systemTweaksSupported: Boolean = false,
    val setpropSupported: Boolean = false,
    val diagnosticsMessage: String? = null,
)

/** Privilege-backed system tweak commands outside Xposed host hooking. */
sealed interface SystemTweakCommand {
    data class SetRotationSuggestions(
        val enabled: Boolean,
    ) : SystemTweakCommand

    data class SetShowTouches(
        val enabled: Boolean,
    ) : SystemTweakCommand

    data class SetSystemProp(
        val key: String,
        val value: String,
    ) : SystemTweakCommand
}

/** Shared strict input validators for Build property keys, Android package names, and `setprop` inputs. */
object SpoofValidation {
    val BUILD_PROP_KEY_REGEX = Regex("^[A-Z0-9_]+$")
    val SYSTEM_PROP_KEY_REGEX = Regex("^[a-zA-Z0-9][a-zA-Z0-9._-]*$")
    val PACKAGE_NAME_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")

    const val MAX_BUILD_PROP_KEY_LENGTH = 64
    const val MAX_SYSTEM_PROP_KEY_LENGTH = 92
    const val MAX_SYSTEM_PROP_VALUE_BYTES = 91
    const val MAX_PROP_VALUE_LENGTH = 512

    fun isValidBuildPropKey(key: String): Boolean =
        key.isNotEmpty() &&
            key.length <= MAX_BUILD_PROP_KEY_LENGTH &&
            BUILD_PROP_KEY_REGEX.matches(key)

    fun isValidSystemPropKey(key: String): Boolean =
        key.isNotEmpty() &&
            key.length <= MAX_SYSTEM_PROP_KEY_LENGTH &&
            !key.startsWith('.') &&
            !key.endsWith('.') &&
            ".." !in key &&
            SYSTEM_PROP_KEY_REGEX.matches(key)

    private fun hasNoControlChars(value: String): Boolean =
        '\u0000' !in value && '\n' !in value && '\r' !in value

    fun isValidSystemPropValue(value: String): Boolean =
        hasNoControlChars(value) &&
            value.toByteArray(Charsets.UTF_8).size <= MAX_SYSTEM_PROP_VALUE_BYTES

    fun isValidPackageName(packageName: String): Boolean =
        packageName.length <= 255 && PACKAGE_NAME_REGEX.matches(packageName)

    fun isValidPropValue(value: String): Boolean =
        hasNoControlChars(value) && value.length <= MAX_PROP_VALUE_LENGTH
}

/** Built-in device presets available offline and merged ahead of remote `device-model.json`. */
object BuiltInDevicePresets {
    val all: List<DevicePreset> =
        listOf(
            DevicePreset(
                id = "pixel_xl",
                displayName = "Google Pixel XL (Original Photos)",
                props =
                    mapOf(
                        "BRAND" to "google",
                        "MANUFACTURER" to "Google",
                        "MODEL" to "Pixel XL",
                        "DEVICE" to "marlin",
                        "PRODUCT" to "marlin",
                        "BOARD" to "marlin",
                        "HARDWARE" to "marlin",
                        "FINGERPRINT" to "google/marlin/marlin:10/QP1A.191005.007.A3/5972272:user/release-keys",
                    ),
            ),
            DevicePreset(
                id = "pixel_9_pro_xl",
                displayName = "Google Pixel 9 Pro XL",
                props =
                    mapOf(
                        "BRAND" to "google",
                        "MANUFACTURER" to "Google",
                        "MODEL" to "Pixel 9 Pro XL",
                        "DEVICE" to "komodo",
                        "PRODUCT" to "komodo",
                        "HARDWARE" to "komodo",
                        "FINGERPRINT" to "google/komodo/komodo:15/AP4A.250205.002/12872508:user/release-keys",
                    ),
            ),
            DevicePreset(
                id = "pixel_8_pro",
                displayName = "Google Pixel 8 Pro",
                props =
                    mapOf(
                        "BRAND" to "google",
                        "MANUFACTURER" to "Google",
                        "MODEL" to "Pixel 8 Pro",
                        "DEVICE" to "husky",
                        "PRODUCT" to "husky",
                        "HARDWARE" to "husky",
                        "FINGERPRINT" to "google/husky/husky:15/AP4A.250205.002/12872508:user/release-keys",
                    ),
            ),
            DevicePreset(
                id = "rog_phone_8_pro",
                displayName = "ASUS ROG Phone 8 Pro",
                props =
                    mapOf(
                        "BRAND" to "asus",
                        "MANUFACTURER" to "asus",
                        "MODEL" to "ASUS_AI2401",
                        "DEVICE" to "AI2401",
                        "PRODUCT" to "WW_AI2401",
                        "HARDWARE" to "qcom",
                    ),
            ),
            DevicePreset(
                id = "galaxy_s24_ultra",
                displayName = "Samsung Galaxy S24 Ultra",
                props =
                    mapOf(
                        "BRAND" to "samsung",
                        "MANUFACTURER" to "samsung",
                        "MODEL" to "SM-S928B",
                        "DEVICE" to "e3q",
                        "PRODUCT" to "e3qxxx",
                        "HARDWARE" to "qcom",
                    ),
            ),
            DevicePreset(
                id = "oneplus_12",
                displayName = "OnePlus 12",
                props =
                    mapOf(
                        "BRAND" to "OnePlus",
                        "MANUFACTURER" to "OnePlus",
                        "MODEL" to "CPH2581",
                        "DEVICE" to "OP5929L1",
                        "PRODUCT" to "CPH2581EEA",
                        "HARDWARE" to "qcom",
                    ),
            ),
            DevicePreset(
                id = "xiaomi_14_ultra",
                displayName = "Xiaomi 14 Ultra",
                props =
                    mapOf(
                        "BRAND" to "Xiaomi",
                        "MANUFACTURER" to "Xiaomi",
                        "MODEL" to "24030PN60G",
                        "DEVICE" to "aurora",
                        "PRODUCT" to "aurora_global",
                        "HARDWARE" to "qcom",
                    ),
            ),
            DevicePreset(
                id = "sony_xperia_1_vi",
                displayName = "Sony Xperia 1 VI",
                props =
                    mapOf(
                        "BRAND" to "Sony",
                        "MANUFACTURER" to "Sony",
                        "MODEL" to "XQ-EC54",
                        "DEVICE" to "XQ-EC54",
                        "PRODUCT" to "XQ-EC54_EEA",
                        "HARDWARE" to "qcom",
                    ),
            ),
        )
}
