package com.prismkit.toolbox.feature.payload

import com.google.protobuf.ByteString
import com.prismkit.toolbox.feature.payload.extractor.FilePartitionOutputFactory
import com.prismkit.toolbox.feature.payload.extractor.PartitionExtractor
import com.prismkit.toolbox.feature.payload.extractor.PayloadHashMismatchException
import com.prismkit.toolbox.feature.payload.io.HttpRangeRandomAccessSource
import com.prismkit.toolbox.feature.payload.io.LocalFileRandomAccessSource
import com.prismkit.toolbox.feature.payload.io.RandomAccessSource
import com.prismkit.toolbox.feature.payload.parser.PayloadFormatException
import com.prismkit.toolbox.feature.payload.parser.PayloadHeaderParser
import com.prismkit.toolbox.otaproto.InstallOperation
import com.prismkit.toolbox.otaproto.deltaArchiveManifest
import com.prismkit.toolbox.otaproto.extent
import com.prismkit.toolbox.otaproto.installOperation
import com.prismkit.toolbox.otaproto.partitionInfo
import com.prismkit.toolbox.otaproto.partitionUpdate
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PayloadExtractorTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun extractsAllFiveOperationTypesByteForByteAndVerifiesSha256() = runBlocking {
        val blockSize = 4096
        val block0 = TestOtaFixtures.patternBytes(blockSize, seed = 11)
        val block1 = ByteArray(blockSize) // ZERO
        val block2 = ByteArray(blockSize) // DISCARD
        val block3 = TestOtaFixtures.patternBytes(blockSize, seed = 22)
        val block4 = TestOtaFixtures.patternBytes(blockSize, seed = 33)
        val block5 = TestOtaFixtures.patternBytes(blockSize, seed = 44)
        val expectedBytes = block0 + block1 + block2 + block3 + block4 + block5

        val payloadBin =
            TestOtaFixtures.buildPayloadBin(
                partitions =
                    listOf(
                        TestOtaFixtures.PartitionSpec(
                            name = "system_a",
                            expectedOutputBytes = expectedBytes,
                            ops =
                                listOf(
                                    TestOtaFixtures.OpSpec(InstallOperation.Type.REPLACE, 0L, 1L, block0),
                                    TestOtaFixtures.OpSpec(InstallOperation.Type.ZERO, 1L, 1L),
                                    TestOtaFixtures.OpSpec(InstallOperation.Type.DISCARD, 2L, 1L),
                                    TestOtaFixtures.OpSpec(InstallOperation.Type.REPLACE_BZ, 3L, 1L, block3),
                                    TestOtaFixtures.OpSpec(InstallOperation.Type.REPLACE_XZ, 4L, 1L, block4),
                                    TestOtaFixtures.OpSpec(InstallOperation.Type.REPLACE_ZSTD, 5L, 1L, block5),
                                ),
                        ),
                    ),
            )
        val payloadFile = File(tempFolder.root, "all-ops.bin").apply { writeBytes(payloadBin) }
        val outputDir = File(tempFolder.root, "out")

        LocalFileRandomAccessSource.fromFile(payloadFile).use { source ->
            val parsed = PayloadHeaderParser.parse(source, "all-ops.bin")
            val entry = parsed.partitions.single()
            assertEquals(listOf("RAW", "ZERO", "BZ2", "XZ", "ZSTD"), entry.compressionTypes)

            val result =
                PartitionExtractor.extract(
                    source = source,
                    dataSectionOffset = parsed.metadata.payloadDataOffset,
                    blockSize = parsed.metadata.blockSize,
                    partition = entry,
                    outputFactory = FilePartitionOutputFactory(outputDir),
                )

            assertTrue(result.verified)
            assertEquals(expectedBytes.size.toLong(), result.sizeBytes)
            val actualBytes = File(outputDir, "system_a.img").readBytes()
            assertArrayEquals(expectedBytes, actualBytes)
            assertFalse(File(outputDir, "system_a.img.part").exists())
        }
    }

    @Test
    fun extractsOutOfOrderExtentsWithSparseHoleAndClampedTail() = runBlocking {
        val blockSize = 4096
        val block0 = TestOtaFixtures.patternBytes(blockSize, seed = 55)
        val block1SparseZeros = ByteArray(blockSize)
        val block2 = TestOtaFixtures.patternBytes(blockSize, seed = 66)
        val block3Tail = TestOtaFixtures.patternBytes(777, seed = 77)
        val expectedBytes = block0 + block1SparseZeros + block2 + block3Tail

        val payloadBin =
            TestOtaFixtures.buildPayloadBin(
                partitions =
                    listOf(
                        TestOtaFixtures.PartitionSpec(
                            name = "vendor_boot",
                            expectedOutputBytes = expectedBytes,
                            ops =
                                listOf(
                                    TestOtaFixtures.OpSpec(
                                        type = InstallOperation.Type.REPLACE_ZSTD,
                                        startBlock = 2L,
                                        numBlocks = 2L,
                                        rawPlainBytes = block2 + block3Tail,
                                    ),
                                    TestOtaFixtures.OpSpec(
                                        type = InstallOperation.Type.REPLACE,
                                        startBlock = 0L,
                                        numBlocks = 1L,
                                        rawPlainBytes = block0,
                                    ),
                                ),
                        ),
                    ),
            )
        val payloadFile = File(tempFolder.root, "non-seq.bin").apply { writeBytes(payloadBin) }
        val outputDir = File(tempFolder.root, "out_non_seq")

        LocalFileRandomAccessSource.fromFile(payloadFile).use { source ->
            val parsed = PayloadHeaderParser.parse(source, "non-seq.bin")
            val result =
                PartitionExtractor.extract(
                    source = source,
                    dataSectionOffset = parsed.metadata.payloadDataOffset,
                    blockSize = parsed.metadata.blockSize,
                    partition = parsed.partitions.single(),
                    outputFactory = FilePartitionOutputFactory(outputDir),
                )

            assertTrue(result.verified)
            assertEquals(expectedBytes.size.toLong(), result.sizeBytes)
            assertArrayEquals(expectedBytes, File(outputDir, "vendor_boot.img").readBytes())
        }
    }

    @Test
    fun extractsStoredZipOverHttpRangeEndToEnd() = runBlocking {
        val bootBytes = TestOtaFixtures.patternBytes(8192, seed = 91)
        val initBootBytes = TestOtaFixtures.patternBytes(4096, seed = 92)
        val payloadBin =
            TestOtaFixtures.buildPayloadBin(
                partitions =
                    listOf(
                        TestOtaFixtures.PartitionSpec(
                            name = "boot",
                            expectedOutputBytes = bootBytes,
                            ops =
                                listOf(
                                    TestOtaFixtures.OpSpec(
                                        type = InstallOperation.Type.REPLACE_ZSTD,
                                        startBlock = 0L,
                                        numBlocks = 2L,
                                        rawPlainBytes = bootBytes,
                                    ),
                                ),
                        ),
                        TestOtaFixtures.PartitionSpec(
                            name = "init_boot",
                            expectedOutputBytes = initBootBytes,
                            ops =
                                listOf(
                                    TestOtaFixtures.OpSpec(
                                        type = InstallOperation.Type.REPLACE_BZ,
                                        startBlock = 0L,
                                        numBlocks = 1L,
                                        rawPlainBytes = initBootBytes,
                                    ),
                                ),
                        ),
                    ),
            )
        val zipBytes =
            TestOtaFixtures.buildZip(
                entries =
                    listOf(
                        TestOtaFixtures.ZipEntrySpec("payload.bin", payloadBin, deflate = false),
                    ),
            )
        val outputDir = File(tempFolder.root, "out_http")

        MockWebServer().use { server ->
            server.dispatcher = TestOtaFixtures.RangeServerDispatcher(zipBytes)
            server.start()

            HttpRangeRandomAccessSource.open(
                url = server.url("/full-ota.zip").toString(),
                windowSizeBytes = 8192,
            ).use { source ->
                val parsed = PayloadHeaderParser.parse(source, "full-ota.zip")
                val factory = FilePartitionOutputFactory(outputDir)
                for (entry in parsed.partitions) {
                    val res =
                        PartitionExtractor.extract(
                            source = source,
                            dataSectionOffset = parsed.metadata.payloadDataOffset,
                            blockSize = parsed.metadata.blockSize,
                            partition = entry,
                            outputFactory = factory,
                        )
                    assertTrue(res.verified)
                }
            }
        }

        assertArrayEquals(bootBytes, File(outputDir, "boot.img").readBytes())
        assertArrayEquals(initBootBytes, File(outputDir, "init_boot.img").readBytes())
    }

    @Test
    fun extractsExplicitZeroBytePartitionCleanly() = runBlocking {
        val payloadBin =
            TestOtaFixtures.buildPayloadBin(
                partitions =
                    listOf(
                        TestOtaFixtures.PartitionSpec(
                            name = "empty_part",
                            expectedOutputBytes = ByteArray(0),
                            ops = emptyList(),
                        ),
                    ),
            )
        val file = File(tempFolder.root, "empty-part.bin").apply { writeBytes(payloadBin) }
        val outDir = File(tempFolder.root, "out_empty")

        LocalFileRandomAccessSource.fromFile(file).use { source ->
            val parsed = PayloadHeaderParser.parse(source, "empty-part.bin")
            val res =
                PartitionExtractor.extract(
                    source = source,
                    dataSectionOffset = parsed.metadata.payloadDataOffset,
                    blockSize = parsed.metadata.blockSize,
                    partition = parsed.partitions.single(),
                    outputFactory = FilePartitionOutputFactory(outDir),
                )
            assertTrue(res.verified)
            assertEquals(0L, res.sizeBytes)
            assertEquals(0L, File(outDir, "empty_part.img").length())
        }
    }

    @Test
    fun rejectsOperationBlobSha256Mismatch() = runBlocking {
        val bootBytes = TestOtaFixtures.patternBytes(4096, seed = 8)
        val manifest =
            deltaArchiveManifest {
                blockSize = 4096
                partitions +=
                    partitionUpdate {
                        partitionName = "boot"
                        newPartitionInfo =
                            partitionInfo {
                                size = 4096L
                                hash = ByteString.copyFrom(TestOtaFixtures.sha256(bootBytes))
                            }
                        operations +=
                            installOperation {
                                type = InstallOperation.Type.REPLACE
                                dataOffset = 0L
                                dataLength = 4096L
                                dataSha256Hash = ByteString.copyFrom(ByteArray(32) { 0x11 })
                                dstExtents +=
                                    extent {
                                        startBlock = 0L
                                        numBlocks = 1L
                                    }
                            }
                    }
            }
        val payloadBin = wrapRawPayload(manifest.toByteArray(), bootBytes)
        val file = File(tempFolder.root, "bad-op-hash.bin").apply { writeBytes(payloadBin) }
        val outDir = File(tempFolder.root, "out_bad_op_hash")

        LocalFileRandomAccessSource.fromFile(file).use { source ->
            val parsed = PayloadHeaderParser.parse(source, "bad-op-hash.bin")
            try {
                PartitionExtractor.extract(
                    source = source,
                    dataSectionOffset = parsed.metadata.payloadDataOffset,
                    blockSize = parsed.metadata.blockSize,
                    partition = parsed.partitions.single(),
                    outputFactory = FilePartitionOutputFactory(outDir),
                )
                fail("Expected PayloadHashMismatchException")
            } catch (_: PayloadHashMismatchException) {
                assertFalse(File(outDir, "boot.img.part").exists())
            }
        }
    }

    @Test
    fun rejectsTruncatedOperationStreamWithoutOpHash() = runBlocking {
        val manifest =
            deltaArchiveManifest {
                blockSize = 4096
                partitions +=
                    partitionUpdate {
                        partitionName = "boot"
                        newPartitionInfo =
                            partitionInfo {
                                size = 4096L
                            }
                        operations +=
                            installOperation {
                                type = InstallOperation.Type.REPLACE
                                dataOffset = 0L
                                dataLength = 128L
                                dstExtents +=
                                    extent {
                                        startBlock = 0L
                                        numBlocks = 1L
                                    }
                            }
                    }
            }
        val payloadBin = wrapRawPayload(manifest.toByteArray(), ByteArray(128))
        val file = File(tempFolder.root, "truncated-op.bin").apply { writeBytes(payloadBin) }
        val outDir = File(tempFolder.root, "out_truncated_op")

        LocalFileRandomAccessSource.fromFile(file).use { source ->
            val parsed = PayloadHeaderParser.parse(source, "truncated-op.bin")
            try {
                PartitionExtractor.extract(
                    source = source,
                    dataSectionOffset = parsed.metadata.payloadDataOffset,
                    blockSize = parsed.metadata.blockSize,
                    partition = parsed.partitions.single(),
                    outputFactory = FilePartitionOutputFactory(outDir),
                )
                fail("Expected EOFException for truncated op stream")
            } catch (_: EOFException) {
                assertFalse(File(outDir, "boot.img.part").exists())
            }
        }
    }

    @Test
    fun rejectsNegativeOrOverflowingOpDataOffsetAndExtentBlocks() = runBlocking {
        val outDir = File(tempFolder.root, "out_overflow")

        val negOffsetManifest =
            deltaArchiveManifest {
                blockSize = 4096
                partitions +=
                    partitionUpdate {
                        partitionName = "boot"
                        newPartitionInfo = partitionInfo { size = 4096L }
                        operations +=
                            installOperation {
                                type = InstallOperation.Type.REPLACE
                                dataOffset = -10L
                                dataLength = 4096L
                                dstExtents +=
                                    extent {
                                        startBlock = 0L
                                        numBlocks = 1L
                                    }
                            }
                    }
            }
        val negFile = File(tempFolder.root, "neg-offset.bin").apply { writeBytes(wrapRawPayload(negOffsetManifest.toByteArray(), ByteArray(4096))) }
        LocalFileRandomAccessSource.fromFile(negFile).use { source ->
            val parsed = PayloadHeaderParser.parse(source, "neg-offset.bin")
            try {
                PartitionExtractor.extract(
                    source = source,
                    dataSectionOffset = parsed.metadata.payloadDataOffset,
                    blockSize = parsed.metadata.blockSize,
                    partition = parsed.partitions.single(),
                    outputFactory = FilePartitionOutputFactory(outDir),
                )
                fail("Expected PayloadFormatException on negative dataOffset")
            } catch (_: PayloadFormatException) {
                assertFalse(File(outDir, "boot.img.part").exists())
            }
        }

        val overflowExtentManifest =
            deltaArchiveManifest {
                blockSize = 4096
                partitions +=
                    partitionUpdate {
                        partitionName = "boot"
                        newPartitionInfo = partitionInfo { size = 4096L }
                        operations +=
                            installOperation {
                                type = InstallOperation.Type.ZERO
                                dstExtents +=
                                    extent {
                                        startBlock = 1L shl 52 // startBlock * 4096 overflows signed Long
                                        numBlocks = 1L
                                    }
                            }
                    }
            }
        val overflowFile = File(tempFolder.root, "overflow-extent.bin").apply { writeBytes(wrapRawPayload(overflowExtentManifest.toByteArray(), ByteArray(0))) }
        LocalFileRandomAccessSource.fromFile(overflowFile).use { source ->
            val parsed = PayloadHeaderParser.parse(source, "overflow-extent.bin")
            try {
                PartitionExtractor.extract(
                    source = source,
                    dataSectionOffset = parsed.metadata.payloadDataOffset,
                    blockSize = parsed.metadata.blockSize,
                    partition = parsed.partitions.single(),
                    outputFactory = FilePartitionOutputFactory(outDir),
                )
                fail("Expected PayloadFormatException on overflowing startBlock * blockSize")
            } catch (_: PayloadFormatException) {
                assertFalse(File(outDir, "boot.img.part").exists())
            }
        }
    }

    @Test
    fun hashMismatchThrowsAndDeletesPartFile() = runBlocking {
        val bootBytes = TestOtaFixtures.patternBytes(4096, seed = 3)
        val badHash = ByteArray(32) { 0x5A }
        val payloadBin =
            TestOtaFixtures.buildPayloadBin(
                partitions =
                    listOf(
                        TestOtaFixtures.PartitionSpec(
                            name = "boot",
                            expectedOutputBytes = bootBytes,
                            ops = listOf(TestOtaFixtures.OpSpec(InstallOperation.Type.REPLACE, 0L, 1L, bootBytes)),
                            overridePartitionHash = badHash,
                        ),
                    ),
            )
        val file = File(tempFolder.root, "bad-hash.bin").apply { writeBytes(payloadBin) }
        val outDir = File(tempFolder.root, "out_bad_hash")

        LocalFileRandomAccessSource.fromFile(file).use { source ->
            val parsed = PayloadHeaderParser.parse(source, "bad-hash.bin")
            try {
                PartitionExtractor.extract(
                    source = source,
                    dataSectionOffset = parsed.metadata.payloadDataOffset,
                    blockSize = parsed.metadata.blockSize,
                    partition = parsed.partitions.single(),
                    outputFactory = FilePartitionOutputFactory(outDir),
                )
                fail("Expected PayloadHashMismatchException")
            } catch (_: PayloadHashMismatchException) {
                assertFalse(File(outDir, "boot.img.part").exists())
                assertFalse(File(outDir, "boot.img").exists())
            }
        }
    }

    @Test
    fun cancellationMidExtractionDeletesPartFile() = runBlocking {
        val block0 = TestOtaFixtures.patternBytes(4096, seed = 5)
        val block1 = TestOtaFixtures.patternBytes(4096, seed = 6)
        val payloadBin =
            TestOtaFixtures.buildPayloadBin(
                partitions =
                    listOf(
                        TestOtaFixtures.PartitionSpec(
                            name = "boot",
                            expectedOutputBytes = block0 + block1,
                            ops =
                                listOf(
                                    TestOtaFixtures.OpSpec(InstallOperation.Type.REPLACE, 0L, 1L, block0),
                                    TestOtaFixtures.OpSpec(InstallOperation.Type.REPLACE, 1L, 1L, block1),
                                ),
                        ),
                    ),
            )
        val file = File(tempFolder.root, "cancel.bin").apply { writeBytes(payloadBin) }
        val outDir = File(tempFolder.root, "out_cancel")
        val enteredSecondOp = CountDownLatch(1)
        val allowResume = CountDownLatch(1)

        LocalFileRandomAccessSource.fromFile(file).use { inner ->
            val parsed = PayloadHeaderParser.parse(inner, "cancel.bin")
            val blockingSource =
                object : RandomAccessSource {
                    override val length: Long = inner.length
                    private val dataStart = parsed.metadata.payloadDataOffset

                    override fun readAt(
                        offset: Long,
                        buffer: ByteArray,
                        bufferOffset: Int,
                        length: Int,
                    ): Int {
                        if (offset >= dataStart + 4096L) {
                            enteredSecondOp.countDown()
                            allowResume.await(3, TimeUnit.SECONDS)
                        }
                        return inner.readAt(offset, buffer, bufferOffset, length)
                    }

                    override fun close() = inner.close()
                }

            var caughtCancellation = false
            val job =
                launch(Dispatchers.IO) {
                    try {
                        PartitionExtractor.extract(
                            source = blockingSource,
                            dataSectionOffset = parsed.metadata.payloadDataOffset,
                            blockSize = parsed.metadata.blockSize,
                            partition = parsed.partitions.single(),
                            outputFactory = FilePartitionOutputFactory(outDir),
                        )
                    } catch (_: CancellationException) {
                        caughtCancellation = true
                    }
                }

            assertTrue(enteredSecondOp.await(3, TimeUnit.SECONDS))
            job.cancel()
            allowResume.countDown()
            job.join()

            assertTrue(caughtCancellation)
            assertFalse(File(outDir, "boot.img.part").exists())
            assertFalse(File(outDir, "boot.img").exists())
        }
    }

    @Test
    fun rejectsPathTraversalPartitionNamesWithoutWritingFiles() = runBlocking {
        val outDir = File(tempFolder.root, "out_traversal").apply { mkdirs() }
        for (badName in listOf("../evil", "sub/boot", "..", ".", "")) {
            val payloadBin =
                TestOtaFixtures.buildPayloadBin(
                    partitions =
                        listOf(
                            TestOtaFixtures.PartitionSpec(
                                name = badName,
                                expectedOutputBytes = ByteArray(4096),
                                ops = listOf(TestOtaFixtures.OpSpec(InstallOperation.Type.ZERO, 0L, 1L)),
                            ),
                        ),
                )
            val file = File(tempFolder.root, "bad-${badName.hashCode()}.bin").apply { writeBytes(payloadBin) }
            LocalFileRandomAccessSource.fromFile(file).use { source ->
                val parsed = PayloadHeaderParser.parse(source, file.name)
                assertFalse(parsed.partitions.single().safeNameValid)
                try {
                    PartitionExtractor.extract(
                        source = source,
                        dataSectionOffset = parsed.metadata.payloadDataOffset,
                        blockSize = parsed.metadata.blockSize,
                        partition = parsed.partitions.single(),
                        outputFactory = FilePartitionOutputFactory(outDir),
                    )
                    fail("Expected IllegalArgumentException for '$badName'")
                } catch (_: IllegalArgumentException) {
                    // Expected
                }
            }
        }
        assertTrue(outDir.listFiles().isNullOrEmpty())
    }

    @Test
    fun rejectsUnsupportedDeltaOpsWithoutLeavingPartFiles() = runBlocking {
        val outDir = File(tempFolder.root, "out_unsupported")
        for (badOp in listOf(InstallOperation.Type.SOURCE_COPY, InstallOperation.Type.BROTLI_BSDIFF)) {
            val payloadBin =
                TestOtaFixtures.buildPayloadBin(
                    partitions =
                        listOf(
                            TestOtaFixtures.PartitionSpec(
                                name = "system",
                                expectedOutputBytes = ByteArray(4096),
                                ops = listOf(TestOtaFixtures.OpSpec(badOp, 0L, 1L, ByteArray(16))),
                            ),
                        ),
                    minorVersion = 7,
                )
            val file = File(tempFolder.root, "delta-${badOp.name}.bin").apply { writeBytes(payloadBin) }
            LocalFileRandomAccessSource.fromFile(file).use { source ->
                val parsed = PayloadHeaderParser.parse(source, file.name)
                assertTrue(parsed.metadata.isIncremental)
                assertTrue(parsed.partitions.single().hasUnsupportedOps)
                try {
                    PartitionExtractor.extract(
                        source = source,
                        dataSectionOffset = parsed.metadata.payloadDataOffset,
                        blockSize = parsed.metadata.blockSize,
                        partition = parsed.partitions.single(),
                        outputFactory = FilePartitionOutputFactory(outDir),
                    )
                    fail("Expected UnsupportedOperationException for $badOp")
                } catch (_: UnsupportedOperationException) {
                    assertFalse(File(outDir, "system.img.part").exists())
                }
            }
        }
    }

    private fun wrapRawPayload(
        manifestBytes: ByteArray,
        blobs: ByteArray,
    ): ByteArray {
        val header = ByteBuffer.allocate(24).order(ByteOrder.BIG_ENDIAN)
        header.put('C'.code.toByte())
        header.put('r'.code.toByte())
        header.put('A'.code.toByte())
        header.put('U'.code.toByte())
        header.putLong(2L)
        header.putLong(manifestBytes.size.toLong())
        header.putInt(0)
        return ByteArrayOutputStream().apply {
            write(header.array())
            write(manifestBytes)
            write(blobs)
        }.toByteArray()
    }
}
