package com.prismkit.toolbox.backend

import com.prismkit.toolbox.model.BackendHealth
import com.prismkit.toolbox.model.IntegrityFlags
import com.prismkit.toolbox.model.KeyboxSummary
import com.prismkit.toolbox.model.PifProfile
import com.prismkit.toolbox.model.RemoteSyncConfig
import com.prismkit.toolbox.model.SecurityPatchConfig
import com.prismkit.toolbox.model.TargetEntry
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RemoteDataSyncServiceTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private class StubIntegrityBackend : IntegrityBackend {
        var pif: PifProfile? = null
        var keybox: String? = null
        var patch: SecurityPatchConfig = SecurityPatchConfig()

        override suspend fun probeHealth(): BackendHealth = BackendHealth(available = true, writable = true)

        override suspend fun readPifProfile(): Result<PifProfile?> = Result.success(pif)

        override suspend fun writePifProfile(profile: PifProfile): Result<Unit> {
            pif = profile
            return Result.success(Unit)
        }

        override suspend fun readKeyboxXml(): Result<String?> = Result.success(keybox)

        override suspend fun readKeyboxSummary(): Result<KeyboxSummary> =
            Result.success(keybox?.let(KeyboxXmlValidator::validate) ?: KeyboxSummary())

        override suspend fun writeKeyboxXml(xml: String): Result<KeyboxSummary> {
            val summary = KeyboxXmlValidator.validate(xml)
            if (!summary.valid) return Result.failure(IllegalArgumentException(summary.parseError))
            keybox = xml
            return Result.success(summary)
        }

        override suspend fun readTargets(): Result<List<TargetEntry>> = Result.success(emptyList())

        override suspend fun writeTargets(targets: List<TargetEntry>): Result<Unit> = Result.success(Unit)

        override suspend fun readSecurityPatch(): Result<SecurityPatchConfig> = Result.success(patch)

        override suspend fun writeSecurityPatch(config: SecurityPatchConfig): Result<Unit> {
            patch = config
            return Result.success(Unit)
        }

        override suspend fun readIntegrityFlags(): Result<IntegrityFlags> = Result.success(IntegrityFlags())

        override suspend fun writeIntegrityFlags(flags: IntegrityFlags): Result<Unit> = Result.success(Unit)

        override suspend fun hasBackup(artifact: BackupArtifact): Boolean = false

        override suspend fun restoreBackup(artifact: BackupArtifact): Result<Unit> = Result.success(Unit)

        override suspend fun restoreAllBackups(): Result<Int> = Result.success(0)
    }

    private fun fakeClient(responses: Map<String, Pair<Int, String>>): Pair<OkHttpClient, List<String>> {
        val requestedPaths = mutableListOf<String>()
        val client =
            OkHttpClient.Builder()
                .addInterceptor(
                    Interceptor { chain ->
                        val req = chain.request()
                        val fileName = req.url.pathSegments.lastOrNull().orEmpty()
                        requestedPaths += fileName
                        val (code, body) = responses[fileName] ?: (404 to "Not Found")
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(code)
                            .message("OK")
                            .body(body.toResponseBody("application/json".toMediaType()))
                            .build()
                    },
                ).build()
        return client to requestedPaths
    }

    @Test
    fun rejectsNonHttpsEndpointByDefault() =
        runTest {
            val store = InMemoryRemoteSyncConfigStore()
            val service =
                RemoteDataSyncService(
                    configStore = store,
                    cacheDir = File(tempFolder.root, "cache"),
                )

            val res = service.updateConfig { it.copy(baseUrl = "http://insecure.example.test/data") }
            assertTrue(res.isFailure)
        }

    @Test
    fun checksUpdateVersionSyncsSchemasAndAppliesToBackendWhenEnabled() =
        runTest {
            val validKeybox = TestKeyboxFixtures.createValidKeyboxXml("SYNC-DEV")
            val (client, requested) =
                fakeClient(
                    mapOf(
                        "date-update.txt" to (200 to "20261121\n"),
                        "Pif-props.json" to
                            (
                                200 to
                                    """
                                    {
                                      "MANUFACTURER": "Google",
                                      "MODEL": "Pixel 9a",
                                      "PRODUCT": "tegu_beta",
                                      "DEVICE": "tegu",
                                      "FINGERPRINT": "google/tegu_beta/tegu:16/BP22/99:user/release-keys",
                                      "SECURITY_PATCH": "2026-11-05",
                                      "DEVICE_INITIAL_SDK_INT": 35
                                    }
                                    """.trimIndent()
                            ),
                        "device-model.json" to
                            (
                                200 to
                                    """
                                    {
                                      "pixel_9a": {
                                        "MANUFACTURER": "Google",
                                        "MODEL": "Pixel 9a"
                                      }
                                    }
                                    """.trimIndent()
                            ),
                        "app-props.json" to
                            (
                                200 to
                                    """
                                    {
                                      "com.tencent.tmgp.sgame": {
                                        "MODEL": "24031PN0DC",
                                        "MANUFACTURER": "Xiaomi"
                                      }
                                    }
                                    """.trimIndent()
                            ),
                        "Keybox.xml" to (200 to validKeybox),
                    ),
                )

            val store =
                InMemoryRemoteSyncConfigStore(
                    RemoteSyncConfig(
                        baseUrl = "https://sync.example.test/Toolbox-data",
                        autoUpdatePif = true,
                        autoUpdatePatch = true,
                        autoUpdateKeybox = false,
                        lastDateVersion = "20261101",
                    ),
                )
            val fixedClock = Clock.fixed(Instant.parse("2026-11-21T03:00:00Z"), ZoneOffset.UTC)
            val service =
                RemoteDataSyncService(
                    configStore = store,
                    cacheDir = File(tempFolder.root, "cache"),
                    httpClient = client,
                    clock = fixedClock,
                )

            service.initialize()
            val checked = service.checkForUpdates().getOrThrow()
            assertTrue(checked.updateAvailable)
            assertEquals("20261121", checked.remoteDateVersion)

            val backend = StubIntegrityBackend()
            val synced = service.syncNow(applyToBackend = backend).getOrThrow()
            assertFalse(synced.updateAvailable)
            assertEquals("20261121", synced.localDateVersion)
            assertTrue(synced.cachedPifAvailable)
            assertEquals(1, synced.cachedDeviceModelsCount)
            assertEquals(1, synced.cachedAppPropsCount)

            // Keybox must NOT be fetched unless autoUpdateKeybox is explicitly true.
            assertFalse("Keybox.xml" in requested)
            assertNull(backend.keybox)
            assertEquals("Pixel 9a", backend.pif?.model)
            assertEquals("20261105", backend.patch.all)

            // Enabling autoUpdateKeybox fetches, validates, caches, and applies Keybox.xml.
            service.updateConfig { it.copy(autoUpdateKeybox = true) }.getOrThrow()
            val syncedWithKeybox = service.syncNow(applyToBackend = backend).getOrThrow()
            assertTrue("Keybox.xml" in requested)
            assertNotNull(backend.keybox)
            assertEquals("SYNC-DEV", syncedWithKeybox.cachedKeyboxSummary?.deviceId)
        }

    @Test
    fun invalidRemoteJsonAbortsWithoutClobberingExistingValidCache() =
        runTest {
            val cacheDir = File(tempFolder.root, "cache")
            val validPif =
                """
                {
                  "MANUFACTURER": "Google",
                  "MODEL": "Pixel 8",
                  "FINGERPRINT": "google/shiba/shiba:15/AP31/1:user/release-keys",
                  "SECURITY_PATCH": "2025-05-05"
                }
                """.trimIndent()

            val (validClient, _) =
                fakeClient(
                    mapOf(
                        "date-update.txt" to (200 to "20261110\n"),
                        "Pif-props.json" to (200 to validPif),
                    ),
                )
            val store =
                InMemoryRemoteSyncConfigStore(
                    RemoteSyncConfig(baseUrl = "https://sync.example.test/data"),
                )
            val service1 = RemoteDataSyncService(store, cacheDir, validClient)
            assertTrue(service1.syncNow().isSuccess)
            assertEquals("Pixel 8", service1.readCachedPifProfile()?.model)

            val (corruptClient, _) =
                fakeClient(
                    mapOf(
                        "date-update.txt" to (200 to "20261121\n"),
                        "Pif-props.json" to (200 to "{not-valid-json"),
                    ),
                )
            val service2 = RemoteDataSyncService(store, cacheDir, corruptClient)
            val failed = service2.syncNow()
            assertTrue(failed.isFailure)
            // Existing valid cache & localDateVersion remain untouched.
            assertEquals("Pixel 8", service2.readCachedPifProfile()?.model)
            assertEquals("20261110", store.read().lastDateVersion)
        }

    @Test
    fun baseUrlChangeResetsVersionAndNonWritableBackendFailsBeforeCacheWrite() =
        runTest {
            val cacheDir = File(tempFolder.root, "cache")
            val validPif =
                """
                {
                  "MANUFACTURER": "Google",
                  "MODEL": "Pixel 9",
                  "FINGERPRINT": "google/tokay/tokay:15/AP31/1:user/release-keys",
                  "SECURITY_PATCH": "2025-05-05"
                }
                """.trimIndent()
            val (client, _) =
                fakeClient(
                    mapOf(
                        "date-update.txt" to (200 to "20261001\n"),
                        "Pif-props.json" to (200 to validPif),
                    ),
                )
            val store =
                InMemoryRemoteSyncConfigStore(
                    RemoteSyncConfig(
                        baseUrl = "https://repo-a.example.test/data",
                        autoUpdatePif = true,
                        lastDateVersion = "20261125",
                    ),
                )
            val service = RemoteDataSyncService(store, cacheDir, client)
            service.initialize()

            // Changing baseUrl must clear stale lastDateVersion so older-dated Repo B still checks cleanly.
            service.updateConfig { it.copy(baseUrl = "https://repo-b.example.test/data") }.getOrThrow()
            assertEquals("", store.read().lastDateVersion)
            val check = service.checkForUpdates().getOrThrow()
            assertTrue(check.updateAvailable)

            // Reject query/fragment/userInfo in URLs
            assertTrue(RemoteDataSyncService.validateBaseUrl("https://user:pass@host/data").isFailure)
            assertTrue(RemoteDataSyncService.validateBaseUrl("https://host/data?x=1").isFailure)

            // Non-writable backend with autoUpdatePif=true aborts before populating cache
            val readOnlyBackend =
                object : IntegrityBackend by StubIntegrityBackend() {
                    override suspend fun probeHealth(): BackendHealth = BackendHealth(available = false, writable = false)
                }
            val failSync = service.syncNow(applyToBackend = readOnlyBackend)
            assertTrue(failSync.isFailure)
            assertNull(service.readCachedPifProfile())
        }
}
