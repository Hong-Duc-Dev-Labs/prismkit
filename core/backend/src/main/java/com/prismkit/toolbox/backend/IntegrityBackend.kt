package com.prismkit.toolbox.backend

import com.prismkit.toolbox.model.BackendHealth
import com.prismkit.toolbox.model.IntegrityFlags
import com.prismkit.toolbox.model.KeyboxSummary
import com.prismkit.toolbox.model.PifProfile
import com.prismkit.toolbox.model.SecurityPatchConfig
import com.prismkit.toolbox.model.TargetEntry

enum class BackupArtifact {
    KEYBOX,
    TARGET,
    SECURITY_PATCH,
    PIF,
    FLAGS,
}

/**
 * Stable backend boundary for Integrity Fix configuration (Variant 1 TrickyStore/PIF bridge
 * and future Variant 2 `Settings.Secure` / framework DEX bridge).
 */
interface IntegrityBackend {
    suspend fun probeHealth(): BackendHealth

    suspend fun readPifProfile(): Result<PifProfile?>

    suspend fun writePifProfile(profile: PifProfile): Result<Unit>

    suspend fun readKeyboxXml(): Result<String?>

    suspend fun readKeyboxSummary(): Result<KeyboxSummary>

    suspend fun writeKeyboxXml(xml: String): Result<KeyboxSummary>

    suspend fun readTargets(): Result<List<TargetEntry>>

    suspend fun writeTargets(targets: List<TargetEntry>): Result<Unit>

    suspend fun readSecurityPatch(): Result<SecurityPatchConfig>

    suspend fun writeSecurityPatch(config: SecurityPatchConfig): Result<Unit>

    suspend fun readIntegrityFlags(): Result<IntegrityFlags>

    suspend fun writeIntegrityFlags(flags: IntegrityFlags): Result<Unit>

    suspend fun hasBackup(artifact: BackupArtifact): Boolean

    suspend fun restoreBackup(artifact: BackupArtifact): Result<Unit>

    suspend fun restoreAllBackups(): Result<Int>
}
