package com.prismkit.toolbox.model

import kotlinx.serialization.Serializable

@Serializable
enum class VerifiedBootState {
    VERIFIED,
    SELF_SIGNED,
    UNVERIFIED,
    FAILED,
    UNKNOWN,
}

@Serializable
enum class AttestationSecurityLevel {
    SOFTWARE,
    TRUSTED_ENVIRONMENT,
    STRONGBOX,
    UNAVAILABLE,
}

@Serializable
enum class SelinuxMode {
    ENFORCING,
    PERMISSIVE,
    DISABLED,
    UNKNOWN,
}

@Serializable
enum class RebootTarget {
    SYSTEM,
    RECOVERY,
    BOOTLOADER,
}

@Serializable
data class AttestationReport(
    val bootloaderLocked: Boolean? = null,
    val verifiedBootState: VerifiedBootState = VerifiedBootState.UNKNOWN,
    val verifiedBootHashHex: String? = null,
    val securityLevel: AttestationSecurityLevel = AttestationSecurityLevel.UNAVAILABLE,
    val keymasterSecurityLevel: AttestationSecurityLevel = AttestationSecurityLevel.UNAVAILABLE,
    val attestationVersion: Int? = null,
    val keymasterVersion: Int? = null,
    val osPatchLevel: String? = null,
    val certificateChainSize: Int = 0,
    val error: String? = null,
)

@Serializable
data class SystemDiagnostics(
    val deviceModel: String,
    val deviceSubtitle: String,
    val androidVersion: String,
    val sdkInt: Int,
    val securityPatch: String,
    val selinuxMode: SelinuxMode,
    val developerOptionsEnabled: Boolean,
    val adbEnabled: Boolean,
    val backendSummary: String,
)
