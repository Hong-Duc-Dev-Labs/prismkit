package com.prismkit.toolbox.backend

import com.prismkit.toolbox.model.BackendHealth
import com.prismkit.toolbox.model.IntegrityBackendKind
import com.prismkit.toolbox.model.IntegrityFlags
import com.prismkit.toolbox.model.KeyboxSummary
import com.prismkit.toolbox.model.PifProfile
import com.prismkit.toolbox.model.PrivilegeMode
import com.prismkit.toolbox.model.SecurityPatchConfig
import com.prismkit.toolbox.model.TargetEntry
import com.prismkit.toolbox.privilege.PrivilegeProvider
import java.io.IOException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json

/**
 * Variant 1 [IntegrityBackend] bridging TrickyStore (`/data/adb/tricky_store/` files) and
 * PlayIntegrityFix/PlayIntegrityFork (`pif.json` / `custom.pif.json`) via [PrivilegeProvider].
 *
 * All payloads are strictly validated in memory before creating `.bak` backups and performing
 * atomic writes via [PrivilegeProvider.writeFileAtomic]. Raw keybox XML is never logged.
 */
class TrickyStorePifBackend(
    private val privilegeProvider: PrivilegeProvider,
    private val paths: Paths = Paths(),
) : IntegrityBackend {
    data class Paths(
        val trickyStoreDir: String = "/data/adb/tricky_store",
        val keyboxPath: String = "/data/adb/tricky_store/keybox.xml",
        val targetPath: String = "/data/adb/tricky_store/target.txt",
        val securityPatchPath: String = "/data/adb/tricky_store/security_patch.txt",
        val trickyStoreModuleDir: String = "/data/adb/modules/tricky_store",
        val pifModuleDirs: List<String> =
            listOf(
                "/data/adb/modules/playintegrityfix",
                "/data/adb/modules/playintegrityfork",
                "/data/adb/modules/playintegrityfix-inject",
            ),
        val pifCandidateFiles: List<String> =
            listOf(
                "/data/adb/modules/playintegrityfork/custom.pif.json",
                "/data/adb/modules/playintegrityfix/custom.pif.json",
                "/data/adb/modules/playintegrityfix/pif.json",
                "/data/adb/modules/playintegrityfork/pif.json",
                "/data/adb/modules/playintegrityfix-inject/pif.json",
                "/data/adb/pif.json",
            ),
        val integrityFlagsPath: String = "/data/adb/prismkit/integrity_flags.json",
    )

    private val ioMutex = Mutex()

    override suspend fun probeHealth(): BackendHealth =
        ioMutex.withLock {
            val privStatus = privilegeProvider.detectStatus()
            val hasRoot = privStatus.activeMode == PrivilegeMode.ROOT && privStatus.rootGranted
            if (!hasRoot) {
                return@withLock BackendHealth(
                    backendKind = IntegrityBackendKind.TRICKY_STORE_PIF,
                    available = false,
                    writable = false,
                    diagnosticsMessage = "Root access is required to inspect or modify /data/adb modules",
                )
            }

            val trickyModulePresent = dirExists(paths.trickyStoreModuleDir)
            val trickyDirPresent = dirExists(paths.trickyStoreDir)
            val activePifDir = paths.pifModuleDirs.firstOrNull { dirExists(it) }
            val activePifFile = resolveExistingPifPath()
            val pifModuleName = activePifDir?.substringAfterLast('/')

            val keyboxPresent = fileExists(paths.keyboxPath)
            val targetPresent = fileExists(paths.targetPath)
            val patchPresent = fileExists(paths.securityPatchPath)

            val backupPresent =
                BackupArtifact.entries.any { artifact ->
                    val target = artifactPath(artifact, existingPifPath = activePifFile)
                    target != null && fileExists("$target.bak")
                }

            val trickyInstalled = trickyModulePresent || trickyDirPresent
            val pifInstalled = activePifDir != null || activePifFile != null

            BackendHealth(
                backendKind = IntegrityBackendKind.TRICKY_STORE_PIF,
                available = trickyInstalled || pifInstalled,
                writable = true,
                trickyStoreInstalled = trickyInstalled,
                trickyStoreDirPresent = trickyDirPresent,
                pifInstalled = pifInstalled,
                pifModuleName = pifModuleName,
                pifFilePath = activePifFile ?: resolveWritablePifPath(activePifDir),
                keyboxPresent = keyboxPresent,
                targetFilePresent = targetPresent,
                securityPatchFilePresent = patchPresent,
                backupAvailable = backupPresent,
                diagnosticsMessage =
                    when {
                        trickyInstalled && pifInstalled -> "TrickyStore and PIF detected"
                        trickyInstalled -> "TrickyStore detected"
                        pifInstalled -> "PIF detected"
                        else -> "No TrickyStore or PIF module detected under /data/adb"
                    },
            )
        }

    override suspend fun readPifProfile(): Result<PifProfile?> =
        ioMutex.withLock {
            readOptionalUtf8(
                path = resolveExistingPifPath(),
                rootErrorMessage = "Root access is required to read PIF profile",
                defaultValue = null,
            ) { PifProfileCodec.parseJson(it) }
        }

    override suspend fun writePifProfile(profile: PifProfile): Result<Unit> =
        ioMutex.withLock {
            val validated = PifProfileCodec.validate(profile).getOrElse { return@withLock Result.failure(it) }
            val jsonBytes = PifProfileCodec.formatJson(validated).toByteArray(Charsets.UTF_8)
            requireRootAccess().getOrElse { return@withLock Result.failure(it) }
            val pifPath = resolveExistingPifPath() ?: resolveWritablePifPath(paths.pifModuleDirs.firstOrNull { dirExists(it) })
            backupAndWriteAtomic(pifPath, jsonBytes, DEFAULT_MODE_OCTAL)
        }

    override suspend fun readKeyboxXml(): Result<String?> =
        ioMutex.withLock {
            readOptionalUtf8(
                path = paths.keyboxPath,
                rootErrorMessage = "Root access is required to read Keybox XML",
                defaultValue = null,
            ) { Result.success(it) }
        }

    override suspend fun readKeyboxSummary(): Result<KeyboxSummary> =
        ioMutex.withLock {
            readOptionalUtf8(
                path = paths.keyboxPath,
                rootErrorMessage = "Root access is required to inspect Keybox",
                defaultValue = KeyboxSummary(present = false, valid = false),
            ) { Result.success(KeyboxXmlValidator.validate(it)) }
        }

    override suspend fun writeKeyboxXml(xml: String): Result<KeyboxSummary> =
        ioMutex.withLock {
            val summary = KeyboxXmlValidator.validate(xml)
            if (!summary.valid) {
                return@withLock Result.failure(
                    IllegalArgumentException(summary.parseError ?: "Invalid Keybox XML"),
                )
            }
            requireRootAccess().getOrElse { return@withLock Result.failure(it) }
            backupAndWriteAtomic(
                targetPath = paths.keyboxPath,
                bytes = xml.toByteArray(Charsets.UTF_8),
                modeOctal = KEYBOX_MODE_OCTAL,
            ).getOrElse { return@withLock Result.failure(it) }
            Result.success(summary)
        }

    override suspend fun readTargets(): Result<List<TargetEntry>> =
        ioMutex.withLock {
            readOptionalUtf8(
                path = paths.targetPath,
                rootErrorMessage = "Root access is required to read target.txt",
                defaultValue = emptyList(),
            ) { Result.success(TargetListCodec.parse(it)) }
        }

    override suspend fun writeTargets(targets: List<TargetEntry>): Result<Unit> =
        ioMutex.withLock {
            // Validate all package names before checking root or touching disk.
            val preliminary = runCatching { TargetListCodec.format(targets) }.getOrElse { return@withLock Result.failure(it) }
            requireRootAccess().getOrElse { return@withLock Result.failure(it) }

            val existingRaw =
                readOptionalUtf8<String?>(
                    path = paths.targetPath,
                    rootErrorMessage = "Root access is required to update target.txt",
                    defaultValue = null,
                ) { Result.success(it) }.getOrElse { return@withLock Result.failure(it) }
            val formatted =
                if (existingRaw != null) {
                    TargetListCodec.format(targets, existingRaw)
                } else {
                    preliminary
                }
            backupAndWriteAtomic(
                targetPath = paths.targetPath,
                bytes = formatted.toByteArray(Charsets.UTF_8),
                modeOctal = DEFAULT_MODE_OCTAL,
            )
        }

    override suspend fun readSecurityPatch(): Result<SecurityPatchConfig> =
        ioMutex.withLock {
            readOptionalUtf8(
                path = paths.securityPatchPath,
                rootErrorMessage = "Root access is required to read security_patch.txt",
                defaultValue = SecurityPatchConfig(),
            ) { SecurityPatchValidator.parse(it) }
        }

    override suspend fun writeSecurityPatch(config: SecurityPatchConfig): Result<Unit> =
        ioMutex.withLock {
            val formatted = SecurityPatchValidator.format(config).getOrElse { return@withLock Result.failure(it) }
            requireRootAccess().getOrElse { return@withLock Result.failure(it) }
            backupAndWriteAtomic(
                targetPath = paths.securityPatchPath,
                bytes = formatted.toByteArray(Charsets.UTF_8),
                modeOctal = DEFAULT_MODE_OCTAL,
            )
        }

    override suspend fun readIntegrityFlags(): Result<IntegrityFlags> =
        ioMutex.withLock {
            readOptionalUtf8(
                path = paths.integrityFlagsPath,
                rootErrorMessage = "Root access is required to read integrity flags",
                defaultValue = IntegrityFlags(),
            ) { text ->
                runCatching { FLAGS_JSON.decodeFromString(IntegrityFlags.serializer(), text) }
            }
        }

    private suspend inline fun <T> readOptionalUtf8(
        path: String?,
        rootErrorMessage: String,
        defaultValue: T,
        parse: (String) -> Result<T>,
    ): Result<T> {
        if (!hasRootAccess()) {
            return Result.failure(SecurityException(rootErrorMessage))
        }
        if (path == null || !fileExists(path)) {
            return Result.success(defaultValue)
        }
        val bytes = privilegeProvider.readFile(path).getOrElse { return Result.failure(it) }
        return parse(bytes.toString(Charsets.UTF_8))
    }

    override suspend fun writeIntegrityFlags(flags: IntegrityFlags): Result<Unit> =
        ioMutex.withLock {
            val encoded = FLAGS_JSON.encodeToString(IntegrityFlags.serializer(), flags) + "\n"
            requireRootAccess().getOrElse { return@withLock Result.failure(it) }
            backupAndWriteAtomic(
                targetPath = paths.integrityFlagsPath,
                bytes = encoded.toByteArray(Charsets.UTF_8),
                modeOctal = DEFAULT_MODE_OCTAL,
            )
        }

    override suspend fun hasBackup(artifact: BackupArtifact): Boolean =
        ioMutex.withLock {
            if (!hasRootAccess()) return@withLock false
            val target = artifactPath(artifact, existingPifPath = resolveExistingPifPath()) ?: return@withLock false
            fileExists("$target.bak")
        }

    override suspend fun restoreBackup(artifact: BackupArtifact): Result<Unit> =
        ioMutex.withLock {
            restoreArtifactLocked(artifact)
        }

    private data class PreparedRestore(
        val targetPath: String,
        val bytes: ByteArray,
        val modeOctal: String,
    )

    override suspend fun restoreAllBackups(): Result<Int> =
        ioMutex.withLock {
            requireRootAccess().getOrElse { return@withLock Result.failure(it) }
            val activePif = resolveExistingPifPath()
            val prepared = mutableListOf<PreparedRestore>()
            for (artifact in BackupArtifact.entries) {
                val targetPath = artifactPath(artifact, existingPifPath = activePif) ?: continue
                val backupPath = "$targetPath.bak"
                if (!fileExists(backupPath)) continue
                val bytes = privilegeProvider.readFile(backupPath).getOrElse { return@withLock Result.failure(it) }
                validateArtifactBytes(artifact, bytes.toString(Charsets.UTF_8)).getOrElse { return@withLock Result.failure(it) }
                val mode = if (artifact == BackupArtifact.KEYBOX) KEYBOX_MODE_OCTAL else DEFAULT_MODE_OCTAL
                prepared += PreparedRestore(targetPath = targetPath, bytes = bytes, modeOctal = mode)
            }
            for (item in prepared) {
                privilegeProvider.writeFileAtomic(item.targetPath, item.bytes, modeOctal = item.modeOctal)
                    .getOrElse { return@withLock Result.failure(it) }
            }
            Result.success(prepared.size)
        }

    private suspend fun restoreArtifactLocked(artifact: BackupArtifact): Result<Unit> {
        requireRootAccess().getOrElse { return Result.failure(it) }
        val targetPath =
            artifactPath(artifact, existingPifPath = resolveExistingPifPath())
                ?: return Result.failure(IllegalStateException("No target path available for ${artifact.name}"))
        val backupPath = "$targetPath.bak"
        if (!fileExists(backupPath)) {
            return Result.failure(IllegalStateException("No backup file exists for ${artifact.name}"))
        }
        val bytes = privilegeProvider.readFile(backupPath).getOrElse { return Result.failure(it) }
        validateArtifactBytes(artifact, bytes.toString(Charsets.UTF_8)).getOrElse { return Result.failure(it) }
        val mode = if (artifact == BackupArtifact.KEYBOX) KEYBOX_MODE_OCTAL else DEFAULT_MODE_OCTAL
        return privilegeProvider.writeFileAtomic(targetPath, bytes, modeOctal = mode)
    }

    private fun validateArtifactBytes(
        artifact: BackupArtifact,
        text: String,
    ): Result<Unit> =
        when (artifact) {
            BackupArtifact.KEYBOX -> {
                val summary = KeyboxXmlValidator.validate(text)
                if (summary.valid) {
                    Result.success(Unit)
                } else {
                    Result.failure(IllegalArgumentException(summary.parseError ?: "Backup Keybox XML is invalid"))
                }
            }

            BackupArtifact.TARGET ->
                TargetListCodec.parseStrict(text).map { }

            BackupArtifact.SECURITY_PATCH ->
                SecurityPatchValidator.parse(text).map { }

            BackupArtifact.PIF ->
                PifProfileCodec.parseJson(text).flatMap { PifProfileCodec.validate(it) }.map { }

            BackupArtifact.FLAGS ->
                runCatching {
                    FLAGS_JSON.decodeFromString(IntegrityFlags.serializer(), text)
                }.map { }
        }

    private suspend fun backupAndWriteAtomic(
        targetPath: String,
        bytes: ByteArray,
        modeOctal: String,
    ): Result<Unit> {
        if (fileExists(targetPath)) {
            val existing =
                privilegeProvider.readFile(targetPath).getOrElse { err ->
                    return Result.failure(
                        IOException("Failed to read $targetPath before creating backup", err),
                    )
                }
            privilegeProvider.writeFileAtomic(
                path = "$targetPath.bak",
                bytes = existing,
                modeOctal = modeOctal,
            ).getOrElse { err ->
                return Result.failure(
                    IOException("Failed to write backup $targetPath.bak", err),
                )
            }
        }
        return privilegeProvider.writeFileAtomic(
            path = targetPath,
            bytes = bytes,
            modeOctal = modeOctal,
        )
    }

    private suspend fun requireRootAccess(): Result<Unit> =
        if (hasRootAccess()) {
            Result.success(Unit)
        } else {
            Result.failure(SecurityException("Root access is required to modify TrickyStore/PIF configuration"))
        }

    private suspend fun hasRootAccess(): Boolean {
        val status = privilegeProvider.detectStatus()
        return status.activeMode == PrivilegeMode.ROOT && status.rootGranted
    }

    private suspend fun resolveExistingPifPath(): String? =
        paths.pifCandidateFiles.firstOrNull { fileExists(it) }

    private fun resolveWritablePifPath(activePifDir: String?): String =
        when {
            activePifDir != null && activePifDir.endsWith("playintegrityfork") -> "$activePifDir/custom.pif.json"
            activePifDir != null -> "$activePifDir/pif.json"
            else -> paths.pifCandidateFiles.last()
        }

    private suspend fun artifactPath(
        artifact: BackupArtifact,
        existingPifPath: String?,
    ): String? =
        when (artifact) {
            BackupArtifact.KEYBOX -> paths.keyboxPath
            BackupArtifact.TARGET -> paths.targetPath
            BackupArtifact.SECURITY_PATCH -> paths.securityPatchPath
            BackupArtifact.PIF ->
                existingPifPath
                    ?: resolveWritablePifPath(paths.pifModuleDirs.firstOrNull { dirExists(it) })
            BackupArtifact.FLAGS -> paths.integrityFlagsPath
        }

    private suspend fun fileExists(path: String): Boolean =
        privilegeProvider.exec("test", "-f", path).isSuccess

    private suspend fun dirExists(path: String): Boolean =
        privilegeProvider.exec("test", "-d", path).isSuccess

    private inline fun <T, R> Result<T>.flatMap(transform: (T) -> Result<R>): Result<R> =
        fold(onSuccess = transform, onFailure = { Result.failure(it) })

    companion object {
        private const val KEYBOX_MODE_OCTAL = "0600"
        private const val DEFAULT_MODE_OCTAL = "0644"

        private val FLAGS_JSON =
            Json {
                prettyPrint = true
                encodeDefaults = true
                ignoreUnknownKeys = true
            }
    }
}
