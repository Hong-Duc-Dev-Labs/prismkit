package com.prismkit.toolbox.feature.integrity

import com.prismkit.toolbox.backend.BackupArtifact
import com.prismkit.toolbox.backend.InMemoryRemoteSyncConfigStore
import com.prismkit.toolbox.backend.IntegrityBackend
import com.prismkit.toolbox.backend.KeyboxXmlValidator
import com.prismkit.toolbox.backend.RemoteDataSyncService
import com.prismkit.toolbox.model.BackendHealth
import com.prismkit.toolbox.model.IntegrityBackendKind
import com.prismkit.toolbox.model.IntegrityFlags
import com.prismkit.toolbox.model.KeyboxSummary
import com.prismkit.toolbox.model.PifProfile
import com.prismkit.toolbox.model.SecurityPatchConfig
import com.prismkit.toolbox.model.SecurityPatchSource
import com.prismkit.toolbox.model.TargetEntry
import com.prismkit.toolbox.model.TargetMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class IntegrityFixViewModelTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()

    private class FakeIntegrityBackend(
        var writable: Boolean = true,
    ) : IntegrityBackend {
        var pif: PifProfile? = null
        var keyboxXml: String? = null
        var targets: List<TargetEntry> = emptyList()
        var patch: SecurityPatchConfig = SecurityPatchConfig()
        var flags: IntegrityFlags = IntegrityFlags()

        override suspend fun probeHealth(): BackendHealth =
            BackendHealth(
                backendKind = IntegrityBackendKind.TRICKY_STORE_PIF,
                available = writable,
                writable = writable,
                trickyStoreInstalled = writable,
                pifInstalled = writable,
                keyboxPresent = keyboxXml != null,
                targetFilePresent = targets.isNotEmpty(),
                securityPatchFilePresent = !patch.isEmpty,
                backupAvailable = false,
            )

        override suspend fun readPifProfile(): Result<PifProfile?> = Result.success(pif)

        override suspend fun writePifProfile(profile: PifProfile): Result<Unit> {
            if (!writable) return Result.failure(SecurityException("Root required"))
            pif = profile
            return Result.success(Unit)
        }

        override suspend fun readKeyboxXml(): Result<String?> = Result.success(keyboxXml)

        override suspend fun readKeyboxSummary(): Result<KeyboxSummary> =
            Result.success(keyboxXml?.let(KeyboxXmlValidator::validate) ?: KeyboxSummary())

        override suspend fun writeKeyboxXml(xml: String): Result<KeyboxSummary> {
            if (!writable) return Result.failure(SecurityException("Root required"))
            val summary = KeyboxXmlValidator.validate(xml)
            if (!summary.valid) return Result.failure(IllegalArgumentException(summary.parseError))
            keyboxXml = xml
            return Result.success(summary)
        }

        override suspend fun readTargets(): Result<List<TargetEntry>> = Result.success(targets)

        override suspend fun writeTargets(targets: List<TargetEntry>): Result<Unit> {
            if (!writable) return Result.failure(SecurityException("Root required"))
            this.targets = targets
            return Result.success(Unit)
        }

        override suspend fun readSecurityPatch(): Result<SecurityPatchConfig> = Result.success(patch)

        override suspend fun writeSecurityPatch(config: SecurityPatchConfig): Result<Unit> {
            if (!writable) return Result.failure(SecurityException("Root required"))
            patch = config
            return Result.success(Unit)
        }

        override suspend fun readIntegrityFlags(): Result<IntegrityFlags> = Result.success(flags)

        override suspend fun writeIntegrityFlags(flags: IntegrityFlags): Result<Unit> {
            if (!writable) return Result.failure(SecurityException("Root required"))
            this.flags = flags
            return Result.success(Unit)
        }

        override suspend fun hasBackup(artifact: BackupArtifact): Boolean = false

        override suspend fun restoreBackup(artifact: BackupArtifact): Result<Unit> = Result.success(Unit)

        override suspend fun restoreAllBackups(): Result<Int> = Result.success(0)
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun bundleExportImportRoundTripAndQuickActionsUpdateState() =
        runTest(testDispatcher) {
            val backend = FakeIntegrityBackend(writable = true)
            val syncService =
                RemoteDataSyncService(
                    configStore = InMemoryRemoteSyncConfigStore(),
                    cacheDir = File(tempFolder.root, "sync"),
                )
            val fixedClock = Clock.fixed(Instant.parse("2026-11-21T03:00:00Z"), ZoneOffset.UTC)
            val vm =
                IntegrityFixViewModel(
                    appContext = null,
                    backend = backend,
                    remoteSyncService = syncService,
                    installedAppsLoader = {
                        listOf(
                            InstalledAppInfo("com.google.android.gms", "Google Play Services", isSystemApp = true),
                            InstalledAppInfo("com.example.bank", "Example Bank", isSystemApp = false),
                        )
                    },
                    clock = fixedClock,
                )
            advanceUntilIdle()

            // Save PIF, Keybox, Targets, Flags, and Patch from PIF / Today
            val samplePif =
                PifProfile(
                    manufacturer = "Google",
                    model = "Pixel 9 Pro",
                    device = "caiman",
                    product = "caiman_beta",
                    fingerprint = "google/caiman_beta/caiman:16/BP22/1:user/release-keys",
                    securityPatch = "2026-10-05",
                    deviceInitialSdkInt = "35",
                )
            vm.savePifProfile(samplePif)
            advanceUntilIdle()

            val validKeybox = createSelfSignedKeyboxXml()
            vm.importKeyboxBytes(validKeybox.toByteArray(Charsets.UTF_8))
            advanceUntilIdle()
            assertTrue(vm.uiState.value.keyboxSummary.valid)

            vm.setTargetEnabled("com.google.android.gms", true, TargetMode.LEAF)
            advanceUntilIdle()
            vm.addManualTarget("com.custom.manual", TargetMode.GENERATE)
            advanceUntilIdle()
            vm.updateFlag { it.copy(spoofGms = true, spoofKeybox = true) }
            advanceUntilIdle()
            vm.applySecurityPatchFromPif()
            advanceUntilIdle()

            assertEquals("20261005", vm.uiState.value.securityPatch.all)
            assertEquals(SecurityPatchSource.FROM_PIF, vm.uiState.value.securityPatch.source)

            // Export with Keybox included and without Keybox
            val exportedNoKeybox = vm.exportBundleBytes(includeKeybox = false).getOrThrow()
            assertFalse(exportedNoKeybox.toString(Charsets.UTF_8).contains("PRIVATE KEY"))

            val exportedWithKeybox = vm.exportBundleBytes(includeKeybox = true).getOrThrow()
            assertTrue(exportedWithKeybox.toString(Charsets.UTF_8).contains("PRIVATE KEY"))

            // Wipe backend and restore from exported bundle
            backend.pif = null
            backend.keyboxXml = null
            backend.targets = emptyList()
            backend.patch = SecurityPatchConfig()
            backend.flags = IntegrityFlags()
            vm.refresh()
            advanceUntilIdle()
            assertNull(vm.uiState.value.pifProfile)
            assertFalse(vm.uiState.value.keyboxSummary.present)

            vm.importBundleBytes(exportedWithKeybox).getOrThrow()
            advanceUntilIdle()

            val restored = vm.uiState.value
            assertEquals("Pixel 9 Pro", restored.pifProfile?.model)
            assertTrue(restored.keyboxSummary.valid)
            assertEquals(2, restored.targets.size)
            assertEquals(TargetMode.LEAF, restored.targets.first().mode)
            assertEquals("20261005", restored.securityPatch.all)
            assertTrue(restored.flags.spoofGms)
            assertTrue(restored.flags.spoofKeybox)

            // Apply Today patch sets 20261121 from fixedClock
            vm.applySecurityPatchToday()
            advanceUntilIdle()
            assertEquals("20261121", vm.uiState.value.securityPatch.all)
            assertEquals(SecurityPatchSource.TODAY, vm.uiState.value.securityPatch.source)

            // Load raw keybox XML for editor dialog on demand (never retained in IntegrityUiState)
            var loadedXml = ""
            vm.loadRawKeyboxForEditor { loadedXml = it }
            advanceUntilIdle()
            assertTrue(loadedXml.contains("VM-KEYBOX"))

            // Invalid keybox bytes emit ERROR feedback and preserve existing valid summary
            assertTrue(vm.importKeyboxBytes("<!DOCTYPE x><AndroidAttestation/>".toByteArray()).isFailure)
            advanceUntilIdle()
            assertEquals(IntegrityFeedback.ERROR, vm.uiState.value.feedback)
            assertTrue(vm.uiState.value.keyboxSummary.valid)

            // Non-root export fails cleanly rather than exporting an empty bundle
            backend.writable = false
            vm.refresh()
            advanceUntilIdle()
            assertTrue(vm.exportBundleBytes(includeKeybox = false).isFailure)
        }

    private fun createSelfSignedKeyboxXml(): String {
        val kp =
            KeyPairGenerator.getInstance("EC").apply {
                initialize(ECGenParameterSpec("secp256r1"))
            }.generateKeyPair()

        val oidCn = byteArrayOf(0x06, 0x03, 0x55, 0x04, 0x03)
        val oidSig = byteArrayOf(0x06, 0x08, 0x2A, 0x86.toByte(), 0x48, 0xCE.toByte(), 0x3D, 0x04, 0x03, 0x02)
        val sigAlg = tlv(0x30, oidSig)
        val name = tlv(0x30, tlv(0x31, tlv(0x30, oidCn + tlv(0x0C, "VM Test".toByteArray()))))
        val validity =
            tlv(
                0x30,
                tlv(0x17, "260101000000Z".toByteArray()) + tlv(0x17, "360101000000Z".toByteArray()),
            )
        val tbs =
            tlv(
                0x30,
                tlv(0xA0, tlv(0x02, byteArrayOf(0x02))) +
                    tlv(0x02, BigInteger.ONE.toByteArray()) +
                    sigAlg +
                    name +
                    validity +
                    name +
                    kp.public.encoded,
            )
        val sig =
            Signature.getInstance("SHA256withECDSA").run {
                initSign(kp.private)
                update(tbs)
                sign()
            }
        val certDer = tlv(0x30, tbs + sigAlg + tlv(0x03, byteArrayOf(0x00) + sig))
        val keyPem =
            "-----BEGIN PRIVATE KEY-----\n" +
                Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(kp.private.encoded) +
                "\n-----END PRIVATE KEY-----"
        val certPem =
            "-----BEGIN CERTIFICATE-----\n" +
                Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(certDer) +
                "\n-----END CERTIFICATE-----"
        return """
            <AndroidAttestation>
              <Keybox DeviceID="VM-KEYBOX">
                <Key algorithm="ecdsa">
                  <PrivateKey format="pem">$keyPem</PrivateKey>
                  <CertificateChain>
                    <Certificate format="pem">$certPem</Certificate>
                  </CertificateChain>
                </Key>
              </Keybox>
            </AndroidAttestation>
            """.trimIndent()
    }

    private fun tlv(
        tag: Int,
        content: ByteArray,
    ): ByteArray {
        val lenBytes =
            when {
                content.size < 128 -> byteArrayOf(content.size.toByte())
                content.size <= 0xFF -> byteArrayOf(0x81.toByte(), content.size.toByte())
                else ->
                    byteArrayOf(
                        0x82.toByte(),
                        ((content.size ushr 8) and 0xFF).toByte(),
                        (content.size and 0xFF).toByte(),
                    )
            }
        val out = ByteArrayOutputStream()
        out.write(tag)
        out.write(lenBytes)
        out.write(content)
        return out.toByteArray()
    }
}
