package com.prismkit.toolbox.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class PifProfile(
    @SerialName("DEVICE") val device: String = "",
    @SerialName("FINGERPRINT") val fingerprint: String = "",
    @SerialName("MANUFACTURER") val manufacturer: String = "",
    @SerialName("MODEL") val model: String = "",
    @SerialName("PRODUCT") val product: String = "",
    @SerialName("SECURITY_PATCH") val securityPatch: String = "",
    @SerialName("DEVICE_INITIAL_SDK_INT") val deviceInitialSdkInt: String = "",
    val extraProps: Map<String, String> = emptyMap(),
)

@Serializable
data class KeyboxSummary(
    val deviceId: String = "",
    val keyCount: Int = 0,
    val algorithms: Set<String> = emptySet(),
    val certCount: Int = 0,
    val valid: Boolean = false,
    val parseError: String? = null,
    val present: Boolean = false,
)

@Serializable
enum class TargetMode {
    AUTO,
    LEAF,
    GENERATE,
}

@Serializable
data class TargetEntry(
    val packageName: String,
    val mode: TargetMode = TargetMode.AUTO,
)

@Serializable
enum class SecurityPatchSource {
    MANUAL,
    TODAY,
    FROM_PIF,
}

@Serializable
data class SecurityPatchConfig(
    val all: String = "",
    val system: String = "",
    val boot: String = "",
    val vendor: String = "",
    val source: SecurityPatchSource = SecurityPatchSource.MANUAL,
) {
    val isEmpty: Boolean
        get() = all.isBlank() && system.isBlank() && boot.isBlank() && vendor.isBlank()
}

@Serializable
data class IntegrityFlags(
    val spoofGms: Boolean = false,
    val spoofVending: Boolean = false,
    val spoofKeybox: Boolean = false,
    val keyboxAllApps: Boolean = false,
    val forceBrokenTee: Boolean = false,
)

@Serializable
enum class IntegrityBackendKind {
    TRICKY_STORE_PIF,
    SETTINGS_SECURE,
}

@Serializable
data class BackendHealth(
    val backendKind: IntegrityBackendKind = IntegrityBackendKind.TRICKY_STORE_PIF,
    val available: Boolean = false,
    val writable: Boolean = false,
    val trickyStoreInstalled: Boolean = false,
    val trickyStoreDirPresent: Boolean = false,
    val pifInstalled: Boolean = false,
    val pifModuleName: String? = null,
    val pifFilePath: String? = null,
    val keyboxPresent: Boolean = false,
    val targetFilePresent: Boolean = false,
    val securityPatchFilePresent: Boolean = false,
    val backupAvailable: Boolean = false,
    val diagnosticsMessage: String? = null,
)

@Serializable
data class IntegrityBundle(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val exportedAtEpochMs: Long = 0L,
    val pifProfile: PifProfile? = null,
    val targets: List<TargetEntry> = emptyList(),
    val securityPatch: SecurityPatchConfig? = null,
    val integrityFlags: IntegrityFlags? = null,
    val keyboxXml: String? = null,
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

@Serializable
data class RemoteSyncConfig(
    val baseUrl: String = "",
    val autoUpdatePif: Boolean = false,
    val autoUpdateKeybox: Boolean = false,
    val autoUpdatePatch: Boolean = false,
    val lastDateVersion: String = "",
)

@Serializable
data class RemoteSyncStatus(
    val configured: Boolean = false,
    val remoteDateVersion: String? = null,
    val localDateVersion: String = "",
    val updateAvailable: Boolean = false,
    val lastCheckedEpochMs: Long = 0L,
    val lastSyncedEpochMs: Long = 0L,
    val cachedPifAvailable: Boolean = false,
    val cachedDeviceModelsCount: Int = 0,
    val cachedAppPropsCount: Int = 0,
    val cachedKeyboxSummary: KeyboxSummary? = null,
    val lastError: String? = null,
)

@Serializable
data class RemoteDevicePreset(
    val id: String,
    val displayName: String,
    val props: Map<String, String> = emptyMap(),
)

@Serializable
data class RemoteAppPropPreset(
    val packageName: String,
    val presetName: String = "",
    val props: Map<String, String> = emptyMap(),
)
