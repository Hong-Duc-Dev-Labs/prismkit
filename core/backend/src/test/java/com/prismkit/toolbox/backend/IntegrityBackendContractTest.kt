package com.prismkit.toolbox.backend

import com.prismkit.toolbox.model.BackendHealth
import com.prismkit.toolbox.model.IntegrityBackendKind
import com.prismkit.toolbox.model.IntegrityBundle
import com.prismkit.toolbox.model.IntegrityFlags
import com.prismkit.toolbox.model.KeyboxSummary
import com.prismkit.toolbox.model.PifProfile
import com.prismkit.toolbox.model.PrivilegeMode
import com.prismkit.toolbox.model.PrivilegeStatus
import com.prismkit.toolbox.model.SecurityPatchConfig
import com.prismkit.toolbox.model.SecurityPatchSource
import com.prismkit.toolbox.model.ShellResult
import com.prismkit.toolbox.model.TargetEntry
import com.prismkit.toolbox.model.TargetMode
import com.prismkit.toolbox.privilege.PrivilegeProvider
import java.io.FileNotFoundException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IntegrityBackendContractTest {
    private class InMemoryPrivilegeProvider(
        var rootGranted: Boolean = true,
    ) : PrivilegeProvider {
        val dirs =
            mutableSetOf(
                "/data/adb",
                "/data/adb/tricky_store",
                "/data/adb/modules/tricky_store",
                "/data/adb/modules/playintegrityfork",
            )
        val files = linkedMapOf<String, Pair<ByteArray, String>>()

        override val mode: PrivilegeMode
            get() = if (rootGranted) PrivilegeMode.ROOT else PrivilegeMode.STANDARD

        override suspend fun detectStatus(): PrivilegeStatus =
            PrivilegeStatus(
                activeMode = mode,
                rootGranted = rootGranted,
            )

        override suspend fun exec(vararg argv: String): ShellResult {
            if (!rootGranted) return ShellResult(exitCode = 1, stderr = listOf("Permission denied"))
            if (argv.size == 3 && argv[0] == "test" && argv[1] == "-f") {
                return ShellResult(exitCode = if (argv[2] in files) 0 else 1)
            }
            if (argv.size == 3 && argv[0] == "test" && argv[1] == "-d") {
                return ShellResult(exitCode = if (argv[2] in dirs) 0 else 1)
            }
            return ShellResult(exitCode = 0)
        }

        override suspend fun readFile(path: String): Result<ByteArray> {
            if (!rootGranted) return Result.failure(SecurityException("Root required"))
            val entry = files[path] ?: return Result.failure(FileNotFoundException(path))
            return Result.success(entry.first.copyOf())
        }

        override suspend fun writeFileAtomic(
            path: String,
            bytes: ByteArray,
            modeOctal: String,
        ): Result<Unit> {
            if (!rootGranted) return Result.failure(SecurityException("Root required"))
            files[path] = bytes.copyOf() to modeOctal
            return Result.success(Unit)
        }

        override suspend fun grantAppPermission(permission: String): Result<Unit> = Result.success(Unit)
    }

    /**
     * Simulates future Variant 2 backend (`Settings.Secure` + Framework Hook DEX) against the same contract.
     */
    private class FakeSettingsSecureIntegrityBackend : IntegrityBackend {
        private val secureSettings = linkedMapOf<String, String>()
        private val secureBackups = linkedMapOf<String, String>()

        override suspend fun probeHealth(): BackendHealth =
            BackendHealth(
                backendKind = IntegrityBackendKind.SETTINGS_SECURE,
                available = true,
                writable = true,
                trickyStoreInstalled = true,
                pifInstalled = true,
                keyboxPresent = KEY_KEYBOX in secureSettings,
                targetFilePresent = KEY_TARGETS in secureSettings,
                securityPatchFilePresent = KEY_PATCH in secureSettings,
                backupAvailable = secureBackups.isNotEmpty(),
                diagnosticsMessage = "Settings.Secure Framework Hook simulation",
            )

        override suspend fun readPifProfile(): Result<PifProfile?> {
            val raw = secureSettings[KEY_PIF] ?: return Result.success(null)
            return PifProfileCodec.parseJson(raw)
        }

        override suspend fun writePifProfile(profile: PifProfile): Result<Unit> {
            val validated = PifProfileCodec.validate(profile).getOrElse { return Result.failure(it) }
            backupAndPut(KEY_PIF, PifProfileCodec.formatJson(validated))
            return Result.success(Unit)
        }

        override suspend fun readKeyboxXml(): Result<String?> = Result.success(secureSettings[KEY_KEYBOX])

        override suspend fun readKeyboxSummary(): Result<KeyboxSummary> {
            val xml = secureSettings[KEY_KEYBOX] ?: return Result.success(KeyboxSummary(present = false, valid = false))
            return Result.success(KeyboxXmlValidator.validate(xml))
        }

        override suspend fun writeKeyboxXml(xml: String): Result<KeyboxSummary> {
            val summary = KeyboxXmlValidator.validate(xml)
            if (!summary.valid) {
                return Result.failure(IllegalArgumentException(summary.parseError ?: "Invalid XML"))
            }
            backupAndPut(KEY_KEYBOX, xml)
            return Result.success(summary)
        }

        override suspend fun readTargets(): Result<List<TargetEntry>> =
            Result.success(secureSettings[KEY_TARGETS]?.let(TargetListCodec::parse).orEmpty())

        override suspend fun writeTargets(targets: List<TargetEntry>): Result<Unit> {
            val formatted = runCatching { TargetListCodec.format(targets) }.getOrElse { return Result.failure(it) }
            backupAndPut(KEY_TARGETS, formatted)
            return Result.success(Unit)
        }

        override suspend fun readSecurityPatch(): Result<SecurityPatchConfig> {
            val raw = secureSettings[KEY_PATCH] ?: return Result.success(SecurityPatchConfig())
            return SecurityPatchValidator.parse(raw)
        }

        override suspend fun writeSecurityPatch(config: SecurityPatchConfig): Result<Unit> {
            val formatted = SecurityPatchValidator.format(config).getOrElse { return Result.failure(it) }
            backupAndPut(KEY_PATCH, formatted)
            return Result.success(Unit)
        }

        override suspend fun readIntegrityFlags(): Result<IntegrityFlags> {
            val raw = secureSettings[KEY_FLAGS] ?: return Result.success(IntegrityFlags())
            return runCatching {
                kotlinx.serialization.json.Json.decodeFromString(IntegrityFlags.serializer(), raw)
            }
        }

        override suspend fun writeIntegrityFlags(flags: IntegrityFlags): Result<Unit> {
            val raw = kotlinx.serialization.json.Json.encodeToString(IntegrityFlags.serializer(), flags)
            backupAndPut(KEY_FLAGS, raw)
            return Result.success(Unit)
        }

        override suspend fun hasBackup(artifact: BackupArtifact): Boolean =
            keyFor(artifact) in secureBackups

        override suspend fun restoreBackup(artifact: BackupArtifact): Result<Unit> {
            val key = keyFor(artifact)
            val prev =
                secureBackups[key]
                    ?: return Result.failure(IllegalStateException("No backup for $artifact"))
            secureSettings[key] = prev
            return Result.success(Unit)
        }

        override suspend fun restoreAllBackups(): Result<Int> {
            var count = 0
            for (artifact in BackupArtifact.entries) {
                val key = keyFor(artifact)
                val prev = secureBackups[key] ?: continue
                secureSettings[key] = prev
                count++
            }
            return Result.success(count)
        }

        private fun backupAndPut(
            key: String,
            value: String,
        ) {
            secureSettings[key]?.let { secureBackups[key] = it }
            secureSettings[key] = value
        }

        private fun keyFor(artifact: BackupArtifact): String =
            when (artifact) {
                BackupArtifact.KEYBOX -> KEY_KEYBOX
                BackupArtifact.TARGET -> KEY_TARGETS
                BackupArtifact.SECURITY_PATCH -> KEY_PATCH
                BackupArtifact.PIF -> KEY_PIF
                BackupArtifact.FLAGS -> KEY_FLAGS
            }

        private companion object {
            const val KEY_PIF = "prismkit_pif_json"
            const val KEY_KEYBOX = "prismkit_keybox_xml"
            const val KEY_TARGETS = "prismkit_targets"
            const val KEY_PATCH = "prismkit_security_patch"
            const val KEY_FLAGS = "prismkit_integrity_flags"
        }
    }

    @Test
    fun contractSuitePassesForTrickyStorePifBackend() =
        runTest {
            val priv = InMemoryPrivilegeProvider(rootGranted = true)
            val backend = TrickyStorePifBackend(priv)
            runSharedContractSuite(backend, expectedKind = IntegrityBackendKind.TRICKY_STORE_PIF)
        }

    @Test
    fun contractSuitePassesIdenticallyForFakeSettingsSecureBackend() =
        runTest {
            val backend = FakeSettingsSecureIntegrityBackend()
            runSharedContractSuite(backend, expectedKind = IntegrityBackendKind.SETTINGS_SECURE)
        }

    @Test
    fun trickyStoreBackendCreatesBakFilesPreservesTargetCommentsEnforces0600AndGatesNonRoot() =
        runTest {
            val priv = InMemoryPrivilegeProvider(rootGranted = true)
            priv.files["/data/adb/modules/playintegrityfork/custom.pif.json"] =
                """{"FINGERPRINT":"old/fp","DEVICE":"old","spoofProvider":true}""".toByteArray() to "0644"
            priv.files["/data/adb/tricky_store/target.txt"] =
                "# user header\ncom.google.android.gms # keep inline\n".toByteArray() to "0644"

            val backend = TrickyStorePifBackend(priv)
            val health = backend.probeHealth()
            assertTrue(health.trickyStoreInstalled)
            assertTrue(health.pifInstalled)
            assertEquals("playintegrityfork", health.pifModuleName)
            assertEquals("/data/adb/modules/playintegrityfork/custom.pif.json", health.pifFilePath)

            // Updating targets preserves comments and creates target.txt.bak
            assertTrue(
                backend.writeTargets(
                    listOf(
                        TargetEntry("com.google.android.gms", TargetMode.LEAF),
                        TargetEntry("com.android.vending", TargetMode.GENERATE),
                    ),
                ).isSuccess,
            )
            assertTrue("/data/adb/tricky_store/target.txt.bak" in priv.files)
            val targetContent = priv.files.getValue("/data/adb/tricky_store/target.txt").first.toString(Charsets.UTF_8)
            assertTrue(targetContent.contains("# user header"))
            assertTrue(targetContent.contains("com.google.android.gms? # keep inline"))
            assertTrue(targetContent.contains("com.android.vending!"))

            // Keybox writes enforce 0600 permissions and create .bak on second write
            val keybox1 = TestKeyboxFixtures.createValidKeyboxXml("DEV-1")
            val keybox2 = TestKeyboxFixtures.createValidKeyboxXml("DEV-2")
            assertTrue(backend.writeKeyboxXml(keybox1).isSuccess)
            assertEquals("0600", priv.files.getValue("/data/adb/tricky_store/keybox.xml").second)
            assertTrue(backend.writeKeyboxXml(keybox2).isSuccess)
            assertEquals("0600", priv.files.getValue("/data/adb/tricky_store/keybox.xml.bak").second)

            // Invalid XML fails before modifying active keybox or backup
            assertTrue(backend.writeKeyboxXml("<!DOCTYPE foo><AndroidAttestation/>").isFailure)
            assertEquals(
                "DEV-2",
                backend.readKeyboxSummary().getOrThrow().deviceId,
            )

            // Non-root mode blocks writes
            priv.rootGranted = false
            assertFalse(backend.probeHealth().writable)
            assertTrue(backend.writeTargets(emptyList()).isFailure)
        }

    @Test
    fun bundleCodecRoundTripPreservesAndValidatesAllIntegrityData() {
        val validKeybox = TestKeyboxFixtures.createValidKeyboxXml("BUNDLE-DEV")
        val bundle =
            IntegrityBundle(
                schemaVersion = IntegrityBundle.CURRENT_SCHEMA_VERSION,
                exportedAtEpochMs = 1_760_000_000_000L,
                pifProfile =
                    PifProfile(
                        manufacturer = "Google",
                        model = "Pixel 9 Pro",
                        device = "caiman",
                        product = "caiman_beta",
                        fingerprint = "google/caiman_beta/caiman:16/BP22/123:user/release-keys",
                        securityPatch = "2026-10-05",
                        deviceInitialSdkInt = "35",
                        extraProps = mapOf("spoofProvider" to "true"),
                    ),
                targets =
                    listOf(
                        TargetEntry("com.google.android.gms", TargetMode.AUTO),
                        TargetEntry("com.android.vending", TargetMode.LEAF),
                        TargetEntry("com.bank.app", TargetMode.GENERATE),
                    ),
                securityPatch =
                    SecurityPatchConfig(
                        all = "20261005",
                        system = "prop",
                        source = SecurityPatchSource.FROM_PIF,
                    ),
                integrityFlags =
                    IntegrityFlags(
                        spoofGms = true,
                        spoofVending = true,
                        spoofKeybox = true,
                    ),
                keyboxXml = validKeybox,
            )

        val jsonWithKeybox = IntegrityBundleCodec.encode(bundle, includeKeybox = true)
        val decodedWithKeybox = IntegrityBundleCodec.decodeAndValidate(jsonWithKeybox).getOrThrow()
        assertEquals(bundle, decodedWithKeybox)

        val jsonWithoutKeybox = IntegrityBundleCodec.encode(bundle, includeKeybox = false)
        val decodedWithoutKeybox = IntegrityBundleCodec.decodeAndValidate(jsonWithoutKeybox).getOrThrow()
        assertNull(decodedWithoutKeybox.keyboxXml)
        assertEquals(bundle.copy(keyboxXml = null), decodedWithoutKeybox)

        // Reject unsupported schemaVersion and blank FINGERPRINT
        assertTrue(
            IntegrityBundleCodec.decodeAndValidate(
                jsonWithoutKeybox.replace("\"schemaVersion\": 1", "\"schemaVersion\": 99"),
            ).isFailure,
        )
        assertTrue(PifProfileCodec.validate(PifProfile(fingerprint = "")).isFailure)
        val parsedWithNulls =
            PifProfileCodec.parseJson(
                """{"FINGERPRINT":"fp/valid","DEVICE":null,"EXTRA_NULL":null,"MODEL":"Pixel"}""",
            ).getOrThrow()
        assertEquals("", parsedWithNulls.device)
        assertFalse("EXTRA_NULL" in parsedWithNulls.extraProps)
    }

    @Test
    fun restoreAllBackupsIsTransactionalAndRejectsCorruptTargetBackup() =
        runTest {
            val priv = InMemoryPrivilegeProvider(rootGranted = true)
            val backend = TrickyStorePifBackend(priv)

            val validKeybox = TestKeyboxFixtures.createValidKeyboxXml("BACKUP-DEV")
            assertTrue(backend.writeKeyboxXml(validKeybox).isSuccess)
            assertTrue(backend.writeKeyboxXml(TestKeyboxFixtures.createValidKeyboxXml("ACTIVE-DEV")).isSuccess)
            assertTrue(backend.writeTargets(listOf(TargetEntry("com.google.android.gms", TargetMode.AUTO))).isSuccess)

            // Inject a corrupt target.txt.bak after keybox.xml.bak already exists
            priv.files["/data/adb/tricky_store/target.txt.bak"] = "not a valid target line!!!\n".toByteArray() to "0644"

            val restoreResult = backend.restoreAllBackups()
            assertTrue(restoreResult.isFailure)
            // Transactional check: keybox.xml must still remain ACTIVE-DEV and target.txt untouched!
            assertEquals("ACTIVE-DEV", backend.readKeyboxSummary().getOrThrow().deviceId)
            assertEquals(listOf(TargetEntry("com.google.android.gms", TargetMode.AUTO)), backend.readTargets().getOrThrow())

            // Valid single keybox backup restore preserves 0600 mode
            assertTrue(backend.restoreBackup(BackupArtifact.KEYBOX).isSuccess)
            assertEquals("BACKUP-DEV", backend.readKeyboxSummary().getOrThrow().deviceId)
            assertEquals("0600", priv.files.getValue("/data/adb/tricky_store/keybox.xml").second)
        }

    private suspend fun runSharedContractSuite(
        backend: IntegrityBackend,
        expectedKind: IntegrityBackendKind,
    ) {
        val initialHealth = backend.probeHealth()
        assertEquals(expectedKind, initialHealth.backendKind)
        assertTrue(initialHealth.writable)

        // 1. PIF write/read & extraProps preservation
        val pif1 =
            PifProfile(
                manufacturer = "Google",
                model = "Pixel 8",
                device = "shiba",
                product = "shiba",
                fingerprint = "google/shiba/shiba:15/AP31/1:user/release-keys",
                securityPatch = "2025-05-05",
                deviceInitialSdkInt = "34",
                extraProps = mapOf("spoofVendingSdk" to "true"),
            )
        val pif2 = pif1.copy(model = "Pixel 9", device = "tokay")
        assertTrue(backend.writePifProfile(pif1).isSuccess)
        assertEquals(pif1, backend.readPifProfile().getOrThrow())
        assertTrue(backend.writePifProfile(pif2).isSuccess)
        assertEquals(pif2, backend.readPifProfile().getOrThrow())
        assertTrue(backend.hasBackup(BackupArtifact.PIF))

        // 2. Keybox write/read/summary & invalid rejection
        val xml1 = TestKeyboxFixtures.createValidKeyboxXml("CONTRACT-1")
        val xml2 = TestKeyboxFixtures.createValidKeyboxXml("CONTRACT-2")
        val summary1 = backend.writeKeyboxXml(xml1).getOrThrow()
        assertTrue(summary1.valid)
        assertEquals("CONTRACT-1", summary1.deviceId)
        assertTrue(backend.writeKeyboxXml(xml2).isSuccess)
        assertEquals("CONTRACT-2", backend.readKeyboxSummary().getOrThrow().deviceId)
        assertNotNull(backend.readKeyboxXml().getOrThrow())
        assertTrue(backend.writeKeyboxXml("<bad/>").isFailure)
        assertEquals("CONTRACT-2", backend.readKeyboxSummary().getOrThrow().deviceId)

        // 3. Targets write/read
        val targets =
            listOf(
                TargetEntry("com.google.android.gms", TargetMode.AUTO),
                TargetEntry("com.android.vending", TargetMode.LEAF),
                TargetEntry("com.example.wallet", TargetMode.GENERATE),
            )
        assertTrue(backend.writeTargets(targets).isSuccess)
        assertEquals(targets, backend.readTargets().getOrThrow())

        // 4. Security patch write/read & invalid rejection
        val patch = SecurityPatchConfig(all = "20261105", boot = "prop")
        assertTrue(backend.writeSecurityPatch(patch).isSuccess)
        val readPatch = backend.readSecurityPatch().getOrThrow()
        assertEquals("20261105", readPatch.all)
        assertEquals("prop", readPatch.boot)
        assertTrue(backend.writeSecurityPatch(SecurityPatchConfig(all = "20250230")).isFailure)
        assertEquals("20261105", backend.readSecurityPatch().getOrThrow().all)

        // 5. Flags write/read
        val flags = IntegrityFlags(spoofGms = true, spoofKeybox = true, forceBrokenTee = true)
        assertTrue(backend.writeIntegrityFlags(flags).isSuccess)
        assertEquals(flags, backend.readIntegrityFlags().getOrThrow())

        // 6. Backup restore returns previous PIF & Keybox
        val restoredCount = backend.restoreAllBackups().getOrThrow()
        assertTrue(restoredCount >= 2)
        assertEquals("Pixel 8", backend.readPifProfile().getOrThrow()?.model)
        assertEquals("CONTRACT-1", backend.readKeyboxSummary().getOrThrow().deviceId)
    }
}
