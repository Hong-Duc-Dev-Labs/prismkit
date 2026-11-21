package com.prismkit.toolbox.feature.payload

import com.prismkit.toolbox.feature.payload.io.HttpRangeException
import com.prismkit.toolbox.feature.payload.io.HttpRangeRandomAccessSource
import com.prismkit.toolbox.feature.payload.io.LocalFileRandomAccessSource
import com.prismkit.toolbox.feature.payload.io.PayloadSourceException
import com.prismkit.toolbox.feature.payload.io.RangeNotSupportedException
import com.prismkit.toolbox.feature.payload.parser.PayloadFormatException
import com.prismkit.toolbox.feature.payload.parser.PayloadHeaderParser
import com.prismkit.toolbox.feature.payload.parser.ZipPayloadLocator
import com.prismkit.toolbox.otaproto.InstallOperation
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ZipPayloadLocatorTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun locatesStoredPayloadAndDeflatedOtaMetadataWithLfhExtraPadding() {
        val bootPlain = TestOtaFixtures.patternBytes(4096, seed = 7)
        val payloadBin =
            TestOtaFixtures.buildPayloadBin(
                partitions =
                    listOf(
                        TestOtaFixtures.PartitionSpec(
                            name = "boot",
                            expectedOutputBytes = bootPlain,
                            ops =
                                listOf(
                                    TestOtaFixtures.OpSpec(
                                        type = InstallOperation.Type.REPLACE_ZSTD,
                                        startBlock = 0L,
                                        numBlocks = 1L,
                                        rawPlainBytes = bootPlain,
                                    ),
                                ),
                        ),
                    ),
                securityPatchLevel = "",
            )
        val metadataText =
            "post-build=google/husky/husky:15/AP3A.241105/123456:user/release-keys\n" +
                "post-security-patch-level=2026-11-05\n" +
                "pre-device=husky\n"
        val zipBytes =
            TestOtaFixtures.buildZip(
                entries =
                    listOf(
                        TestOtaFixtures.ZipEntrySpec(
                            name = "META-INF/com/android/metadata",
                            data = metadataText.toByteArray(StandardCharsets.UTF_8),
                            deflate = true,
                        ),
                        TestOtaFixtures.ZipEntrySpec(
                            name = "payload.bin",
                            data = payloadBin,
                            deflate = false,
                            lfhExtraBytes = ByteArray(19) { 0x42 },
                        ),
                    ),
            )
        val zipFile = File(tempFolder.root, "ota-standard.zip").apply { writeBytes(zipBytes) }

        LocalFileRandomAccessSource.fromFile(zipFile).use { source ->
            val location = ZipPayloadLocator.locate(source)
            assertFalse(location.isRawPayload)
            assertEquals("2026-11-05", location.otaMetadataProperties["post-security-patch-level"])
            assertEquals("husky", location.otaMetadataProperties["pre-device"])

            val parsed = PayloadHeaderParser.parse(source, "ota-standard.zip")
            assertEquals("2026-11-05", parsed.metadata.securityPatchLevel)
            assertEquals("husky", parsed.metadata.deviceCodename)
            assertEquals(1, parsed.partitions.size)
            assertEquals("boot", parsed.partitions.first().name)
        }
    }

    @Test
    fun locatesPayloadInsideZip64ArchiveWithSentinels() {
        val plain = TestOtaFixtures.patternBytes(4096, seed = 13)
        val payloadBin =
            TestOtaFixtures.buildPayloadBin(
                partitions =
                    listOf(
                        TestOtaFixtures.PartitionSpec(
                            name = "init_boot",
                            expectedOutputBytes = plain,
                            ops =
                                listOf(
                                    TestOtaFixtures.OpSpec(
                                        type = InstallOperation.Type.REPLACE,
                                        startBlock = 0L,
                                        numBlocks = 1L,
                                        rawPlainBytes = plain,
                                    ),
                                ),
                        ),
                    ),
            )
        val zip64Bytes =
            TestOtaFixtures.buildZip(
                entries =
                    listOf(
                        TestOtaFixtures.ZipEntrySpec(
                            name = "payload.bin",
                            data = payloadBin,
                            deflate = false,
                        ),
                    ),
                forceZip64 = true,
            )
        val zip64File = File(tempFolder.root, "ota-zip64.zip").apply { writeBytes(zip64Bytes) }

        LocalFileRandomAccessSource.fromFile(zip64File).use { source ->
            val parsed = PayloadHeaderParser.parse(source, "ota-zip64.zip")
            assertEquals(1, parsed.partitions.size)
            assertEquals("init_boot", parsed.partitions.first().name)
            assertEquals(4096L, parsed.partitions.first().sizeBytes)
        }
    }

    @Test
    fun detectsRawCrAuPayloadWithoutZipWrapper() {
        val plain = TestOtaFixtures.patternBytes(4096, seed = 21)
        val payloadBin =
            TestOtaFixtures.buildPayloadBin(
                partitions =
                    listOf(
                        TestOtaFixtures.PartitionSpec(
                            name = "vendor_boot",
                            expectedOutputBytes = plain,
                            ops =
                                listOf(
                                    TestOtaFixtures.OpSpec(
                                        type = InstallOperation.Type.REPLACE_XZ,
                                        startBlock = 0L,
                                        numBlocks = 1L,
                                        rawPlainBytes = plain,
                                    ),
                                ),
                        ),
                    ),
            )
        val rawFile = File(tempFolder.root, "payload.bin").apply { writeBytes(payloadBin) }

        LocalFileRandomAccessSource.fromFile(rawFile).use { source ->
            val loc = ZipPayloadLocator.locate(source)
            assertTrue(loc.isRawPayload)
            assertEquals(0L, loc.payloadOffset)
            assertEquals(payloadBin.size.toLong(), loc.payloadSize)
        }
    }

    @Test(expected = PayloadFormatException::class)
    fun rejectsDeflatedPayloadBinInZip() {
        val payloadBin =
            TestOtaFixtures.buildPayloadBin(
                partitions =
                    listOf(
                        TestOtaFixtures.PartitionSpec(
                            name = "boot",
                            expectedOutputBytes = ByteArray(4096),
                            ops = listOf(TestOtaFixtures.OpSpec(InstallOperation.Type.ZERO, 0L, 1L)),
                        ),
                    ),
            )
        val zipBytes =
            TestOtaFixtures.buildZip(
                entries =
                    listOf(
                        TestOtaFixtures.ZipEntrySpec(
                            name = "payload.bin",
                            data = payloadBin,
                            deflate = true,
                        ),
                    ),
            )
        val file = File(tempFolder.root, "bad-deflated.zip").apply { writeBytes(zipBytes) }
        LocalFileRandomAccessSource.fromFile(file).use { ZipPayloadLocator.locate(it) }
    }

    @Test(expected = PayloadFormatException::class)
    fun rejectsZeroBlockSizeInManifest() {
        val payloadBin =
            TestOtaFixtures.buildPayloadBin(
                partitions =
                    listOf(
                        TestOtaFixtures.PartitionSpec(
                            name = "boot",
                            expectedOutputBytes = ByteArray(0),
                            ops = emptyList(),
                        ),
                    ),
                blockSize = 0,
            )
        val file = File(tempFolder.root, "zero-blocksize.bin").apply { writeBytes(payloadBin) }
        LocalFileRandomAccessSource.fromFile(file).use { PayloadHeaderParser.parse(it, "zero-blocksize.bin") }
    }

    @Test
    fun httpRangeSourceUsesCustomUserAgentAndBatchesTailReadsWithWindowPrefetch() {
        val plain = TestOtaFixtures.patternBytes(4096, seed = 31)
        val payloadBin =
            TestOtaFixtures.buildPayloadBin(
                partitions =
                    listOf(
                        TestOtaFixtures.PartitionSpec(
                            name = "boot",
                            expectedOutputBytes = plain,
                            ops =
                                listOf(
                                    TestOtaFixtures.OpSpec(
                                        type = InstallOperation.Type.REPLACE_ZSTD,
                                        startBlock = 0L,
                                        numBlocks = 1L,
                                        rawPlainBytes = plain,
                                    ),
                                ),
                        ),
                    ),
            )
        val zipBytes =
            TestOtaFixtures.buildZip(
                entries =
                    listOf(
                        TestOtaFixtures.ZipEntrySpec("META-INF/com/android/metadata", "pre-device=tokay\n".toByteArray()),
                        TestOtaFixtures.ZipEntrySpec("payload.bin", payloadBin, deflate = false),
                    ),
                forceZip64 = true,
            )

        val customUa = "PrismKit-Test-Agent/5.0"
        val dispatcher = TestOtaFixtures.RangeServerDispatcher(zipBytes)
        MockWebServer().use { server ->
            server.dispatcher = dispatcher
            server.start()
            HttpRangeRandomAccessSource.open(
                url = server.url("/ota.zip").toString(),
                userAgent = customUa,
                windowSizeBytes = 16 * 1024,
            ).use { source ->
                val parsed = PayloadHeaderParser.parse(source, "ota.zip")
                assertEquals("tokay", parsed.metadata.deviceCodename)
                assertEquals("boot", parsed.partitions.first().name)
                assertTrue(dispatcher.recordedUserAgents.all { it == customUa })
                assertTrue("Expected prefetched HTTP calls <= 3, got ${source.requestCount}", source.requestCount <= 3)
            }
        }
    }

    @Test
    fun httpRangeSourceHandlesServerCappedShort206ResponsesCleanly() {
        val plain = TestOtaFixtures.patternBytes(8192, seed = 41)
        val payloadBin =
            TestOtaFixtures.buildPayloadBin(
                partitions =
                    listOf(
                        TestOtaFixtures.PartitionSpec(
                            name = "boot",
                            expectedOutputBytes = plain,
                            ops = listOf(TestOtaFixtures.OpSpec(InstallOperation.Type.REPLACE, 0L, 2L, plain)),
                        ),
                    ),
            )
        val zipBytes =
            TestOtaFixtures.buildZip(
                entries = listOf(TestOtaFixtures.ZipEntrySpec("payload.bin", payloadBin, deflate = false)),
            )

        val dispatcher =
            TestOtaFixtures.RangeServerDispatcher(
                data = zipBytes,
                maxRangeBytesPerResponse = 512,
            )
        MockWebServer().use { server ->
            server.dispatcher = dispatcher
            server.start()
            HttpRangeRandomAccessSource.open(
                url = server.url("/capped.zip").toString(),
                windowSizeBytes = 16 * 1024,
            ).use { source ->
                val parsed = PayloadHeaderParser.parse(source, "capped.zip")
                assertEquals("boot", parsed.partitions.single().name)
            }
        }
    }

    @Test
    fun httpRangeSourceFallsBackFrom405HeadToZeroByteRangeProbe() {
        val payloadBin =
            TestOtaFixtures.buildPayloadBin(
                partitions =
                    listOf(
                        TestOtaFixtures.PartitionSpec(
                            name = "boot",
                            expectedOutputBytes = ByteArray(4096),
                            ops = listOf(TestOtaFixtures.OpSpec(InstallOperation.Type.ZERO, 0L, 1L)),
                        ),
                    ),
            )
        val dispatcher = TestOtaFixtures.RangeServerDispatcher(payloadBin, headStatusCode = 405)
        MockWebServer().use { server ->
            server.dispatcher = dispatcher
            server.start()
            HttpRangeRandomAccessSource.open(
                url = server.url("/payload.bin").toString(),
            ).use { source ->
                val parsed = PayloadHeaderParser.parse(source, "payload.bin")
                assertEquals(1, parsed.partitions.size)
                assertTrue(dispatcher.recordedMethodsAndRanges.any { it.startsWith("GET:bytes=0-0") })
            }
        }
    }

    @Test(expected = RangeNotSupportedException::class)
    fun httpRangeSourceRejectsAcceptRangesNone() {
        val dispatcher = TestOtaFixtures.RangeServerDispatcher(ByteArray(4096), acceptRangesHeader = "none")
        MockWebServer().use { server ->
            server.dispatcher = dispatcher
            server.start()
            HttpRangeRandomAccessSource.open(server.url("/none.zip").toString()).close()
        }
    }

    @Test(expected = RangeNotSupportedException::class)
    fun httpRangeSourceRejectsServerReturningHttp200InsteadOf206() {
        val payloadBin = ByteArray(4096)
        val dispatcher =
            TestOtaFixtures.RangeServerDispatcher(
                data = payloadBin,
                acceptRangesHeader = null,
                ignoreRangeWith200 = true,
            )
        MockWebServer().use { server ->
            server.dispatcher = dispatcher
            server.start()
            HttpRangeRandomAccessSource.open(server.url("/no-range.zip").toString()).close()
        }
    }

    @Test(expected = HttpRangeException::class)
    fun httpRangeSourceThrowsHttpRangeExceptionOn403() {
        val dispatcher = TestOtaFixtures.RangeServerDispatcher(ByteArray(64), forceStatusCode = 403)
        MockWebServer().use { server ->
            server.dispatcher = dispatcher
            server.start()
            HttpRangeRandomAccessSource.open(server.url("/expired.zip").toString()).close()
        }
    }

    @Test
    fun httpRangeSourceRejectsMismatchedContentRangeTotal() {
        val data = ByteArray(8192)
        val dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    when (request.method) {
                        "HEAD" ->
                            MockResponse()
                                .setResponseCode(200)
                                .setHeader("Accept-Ranges", "bytes")
                                .setHeader("Content-Length", data.size)
                        else ->
                            MockResponse()
                                .setResponseCode(206)
                                .setHeader("Content-Range", "bytes 0-4095/999999")
                                .setHeader("Content-Length", 4096)
                                .setBody(Buffer().write(ByteArray(4096)))
                    }
            }
        MockWebServer().use { server ->
            server.dispatcher = dispatcher
            server.start()
            HttpRangeRandomAccessSource.open(server.url("/mutated.zip").toString()).use { source ->
                try {
                    source.readAt(0L, ByteArray(16))
                    fail("Expected PayloadSourceException when Content-Range total size changes")
                } catch (_: PayloadSourceException) {
                    // Expected
                }
            }
        }
    }

    @Test
    fun httpRangeSourceCloseAbortsInFlightRequestImmediately() {
        val requestStarted = CountDownLatch(1)
        val allowResponse = CountDownLatch(1)
        val dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (request.method == "HEAD") {
                        return MockResponse()
                            .setResponseCode(200)
                            .setHeader("Accept-Ranges", "bytes")
                            .setHeader("Content-Length", 8192)
                    }
                    requestStarted.countDown()
                    allowResponse.await(5, TimeUnit.SECONDS)
                    return MockResponse()
                        .setResponseCode(206)
                        .setHeader("Content-Range", "bytes 0-4095/8192")
                        .setBody(Buffer().write(ByteArray(4096)))
                }
            }

        MockWebServer().use { server ->
            server.dispatcher = dispatcher
            server.start()
            val source = HttpRangeRandomAccessSource.open(server.url("/slow.zip").toString())
            var readFailed = false
            val readerThread =
                Thread {
                    try {
                        source.readAt(0L, ByteArray(16))
                    } catch (_: IOException) {
                        readFailed = true
                    }
                }
            readerThread.start()
            assertTrue(requestStarted.await(3, TimeUnit.SECONDS))
            source.close()
            readerThread.join(3000)
            allowResponse.countDown()
            assertFalse(readerThread.isAlive)
            assertTrue(readFailed)
        }
    }
}
