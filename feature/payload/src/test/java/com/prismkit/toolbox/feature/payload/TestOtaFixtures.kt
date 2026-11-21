package com.prismkit.toolbox.feature.payload

import com.github.luben.zstd.Zstd
import com.google.protobuf.ByteString
import com.prismkit.toolbox.otaproto.InstallOperation
import com.prismkit.toolbox.otaproto.deltaArchiveManifest
import com.prismkit.toolbox.otaproto.extent
import com.prismkit.toolbox.otaproto.installOperation
import com.prismkit.toolbox.otaproto.partitionInfo
import com.prismkit.toolbox.otaproto.partitionUpdate
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.Deflater
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream

internal object TestOtaFixtures {
    data class OpSpec(
        val type: InstallOperation.Type,
        val startBlock: Long,
        val numBlocks: Long,
        val rawPlainBytes: ByteArray = ByteArray(0),
        val includeOpHash: Boolean = true,
    )

    data class PartitionSpec(
        val name: String,
        val expectedOutputBytes: ByteArray,
        val ops: List<OpSpec>,
        val overridePartitionHash: ByteArray? = null,
    )

    data class ZipEntrySpec(
        val name: String,
        val data: ByteArray,
        val deflate: Boolean = false,
        val lfhExtraBytes: ByteArray = ByteArray(0),
    )

    fun buildPayloadBin(
        partitions: List<PartitionSpec>,
        blockSize: Int = 4096,
        minorVersion: Int = 0,
        securityPatchLevel: String? = "2026-11-05",
        metadataSignatureBytes: ByteArray = ByteArray(0),
    ): ByteArray {
        val blobOut = ByteArrayOutputStream()
        val manifest =
            deltaArchiveManifest {
                this.blockSize = blockSize
                this.minorVersion = minorVersion
                if (securityPatchLevel != null) {
                    this.securityPatchLevel = securityPatchLevel
                }
                for (partSpec in partitions) {
                    val partHash = partSpec.overridePartitionHash ?: sha256(partSpec.expectedOutputBytes)
                    this.partitions +=
                        partitionUpdate {
                            partitionName = partSpec.name
                            newPartitionInfo =
                                partitionInfo {
                                    size = partSpec.expectedOutputBytes.size.toLong()
                                    hash = ByteString.copyFrom(partHash)
                                }
                            for (opSpec in partSpec.ops) {
                                val blobOffset = blobOut.size().toLong()
                                val compressed = compressOpBlob(opSpec.type, opSpec.rawPlainBytes)
                                blobOut.write(compressed)
                                operations +=
                                    installOperation {
                                        type = opSpec.type
                                        if (opSpec.type != InstallOperation.Type.ZERO &&
                                            opSpec.type != InstallOperation.Type.DISCARD
                                        ) {
                                            dataOffset = blobOffset
                                            dataLength = compressed.size.toLong()
                                            if (opSpec.includeOpHash) {
                                                dataSha256Hash = ByteString.copyFrom(sha256(compressed))
                                            }
                                        }
                                        dstExtents +=
                                            extent {
                                                startBlock = opSpec.startBlock
                                                numBlocks = opSpec.numBlocks
                                            }
                                        dstLength = opSpec.numBlocks * blockSize.toLong()
                                    }
                            }
                        }
                }
            }

        val manifestBytes = manifest.toByteArray()
        val header = ByteBuffer.allocate(24).order(ByteOrder.BIG_ENDIAN)
        header.put('C'.code.toByte())
        header.put('r'.code.toByte())
        header.put('A'.code.toByte())
        header.put('U'.code.toByte())
        header.putLong(2L)
        header.putLong(manifestBytes.size.toLong())
        header.putInt(metadataSignatureBytes.size)

        val out = ByteArrayOutputStream()
        out.write(header.array())
        out.write(manifestBytes)
        out.write(metadataSignatureBytes)
        out.write(blobOut.toByteArray())
        return out.toByteArray()
    }

    private fun compressOpBlob(
        type: InstallOperation.Type,
        plain: ByteArray,
    ): ByteArray =
        when (type) {
            InstallOperation.Type.REPLACE -> plain
            InstallOperation.Type.REPLACE_BZ -> {
                val out = ByteArrayOutputStream()
                BZip2CompressorOutputStream(out).use { bz -> bz.write(plain) }
                out.toByteArray()
            }
            InstallOperation.Type.REPLACE_XZ -> {
                val out = ByteArrayOutputStream()
                XZOutputStream(out, LZMA2Options(3)).use { xz -> xz.write(plain) }
                out.toByteArray()
            }
            InstallOperation.Type.REPLACE_ZSTD -> Zstd.compress(plain, 3)
            InstallOperation.Type.ZERO,
            InstallOperation.Type.DISCARD,
            -> ByteArray(0)
            else -> plain
        }

    fun buildZip(
        entries: List<ZipEntrySpec>,
        forceZip64: Boolean = false,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        data class WrittenEntry(
            val nameBytes: ByteArray,
            val method: Int,
            val crc: Long,
            val compSize: Long,
            val uncompSize: Long,
            val lfhOffset: Long,
        )

        val written = ArrayList<WrittenEntry>(entries.size)
        for (entry in entries) {
            val nameBytes = entry.name.toByteArray(StandardCharsets.UTF_8)
            val crc =
                CRC32().apply {
                    update(entry.data)
                }.value
            val compressed =
                if (entry.deflate) {
                    deflateRaw(entry.data)
                } else {
                    entry.data
                }
            val method = if (entry.deflate) 8 else 0
            val lfhOffset = out.size().toLong()

            val lfh = ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN)
            lfh.putInt(0x04034b50)
            lfh.putShort(if (forceZip64) 45 else 20)
            lfh.putShort(0)
            lfh.putShort(method.toShort())
            lfh.putShort(0)
            lfh.putShort(0)
            lfh.putInt(crc.toInt())
            lfh.putInt(compressed.size)
            lfh.putInt(entry.data.size)
            lfh.putShort(nameBytes.size.toShort())
            lfh.putShort(entry.lfhExtraBytes.size.toShort())

            out.write(lfh.array())
            out.write(nameBytes)
            out.write(entry.lfhExtraBytes)
            out.write(compressed)

            written +=
                WrittenEntry(
                    nameBytes = nameBytes,
                    method = method,
                    crc = crc,
                    compSize = compressed.size.toLong(),
                    uncompSize = entry.data.size.toLong(),
                    lfhOffset = lfhOffset,
                )
        }

        val cdOffset = out.size().toLong()
        val cdOut = ByteArrayOutputStream()
        for (item in written) {
            val z64Extra =
                if (forceZip64) {
                    ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN).apply {
                        putShort(0x0001)
                        putShort(24)
                        putLong(item.uncompSize)
                        putLong(item.compSize)
                        putLong(item.lfhOffset)
                    }.array()
                } else {
                    ByteArray(0)
                }

            val cd = ByteBuffer.allocate(46).order(ByteOrder.LITTLE_ENDIAN)
            cd.putInt(0x02014b50)
            cd.putShort(if (forceZip64) 45 else 20)
            cd.putShort(if (forceZip64) 45 else 20)
            cd.putShort(0)
            cd.putShort(item.method.toShort())
            cd.putShort(0)
            cd.putShort(0)
            cd.putInt(item.crc.toInt())
            cd.putInt(if (forceZip64) -1 else item.compSize.toInt())
            cd.putInt(if (forceZip64) -1 else item.uncompSize.toInt())
            cd.putShort(item.nameBytes.size.toShort())
            cd.putShort(z64Extra.size.toShort())
            cd.putShort(0)
            cd.putShort(0)
            cd.putShort(0)
            cd.putInt(0)
            cd.putInt(if (forceZip64) -1 else item.lfhOffset.toInt())

            cdOut.write(cd.array())
            cdOut.write(item.nameBytes)
            cdOut.write(z64Extra)
        }

        val cdBytes = cdOut.toByteArray()
        out.write(cdBytes)

        if (forceZip64) {
            val zip64EocdOffset = out.size().toLong()
            val z64Eocd = ByteBuffer.allocate(56).order(ByteOrder.LITTLE_ENDIAN)
            z64Eocd.putInt(0x06064b50)
            z64Eocd.putLong(44L)
            z64Eocd.putShort(45)
            z64Eocd.putShort(45)
            z64Eocd.putInt(0)
            z64Eocd.putInt(0)
            z64Eocd.putLong(written.size.toLong())
            z64Eocd.putLong(written.size.toLong())
            z64Eocd.putLong(cdBytes.size.toLong())
            z64Eocd.putLong(cdOffset)
            out.write(z64Eocd.array())

            val z64Locator = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
            z64Locator.putInt(0x07064b50)
            z64Locator.putInt(0)
            z64Locator.putLong(zip64EocdOffset)
            z64Locator.putInt(1)
            out.write(z64Locator.array())
        }

        val eocd = ByteBuffer.allocate(22).order(ByteOrder.LITTLE_ENDIAN)
        eocd.putInt(0x06054b50)
        eocd.putShort(if (forceZip64) -1 else 0)
        eocd.putShort(if (forceZip64) -1 else 0)
        eocd.putShort(if (forceZip64) -1 else written.size.toShort())
        eocd.putShort(if (forceZip64) -1 else written.size.toShort())
        eocd.putInt(if (forceZip64) -1 else cdBytes.size)
        eocd.putInt(if (forceZip64) -1 else cdOffset.toInt())
        eocd.putShort(0)
        out.write(eocd.array())

        return out.toByteArray()
    }

    fun sha256(bytes: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(bytes)

    fun patternBytes(
        size: Int,
        seed: Int,
    ): ByteArray = ByteArray(size) { idx -> ((idx * 31 + seed) and 0xFF).toByte() }

    private fun deflateRaw(input: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        return try {
            deflater.setInput(input)
            deflater.finish()
            val out = ByteArrayOutputStream()
            val buf = ByteArray(1024)
            while (!deflater.finished()) {
                val n = deflater.deflate(buf)
                if (n > 0) out.write(buf, 0, n)
            }
            out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    class RangeServerDispatcher(
        private val data: ByteArray,
        private val headStatusCode: Int = 200,
        private val ignoreRangeWith200: Boolean = false,
        private val acceptRangesHeader: String? = "bytes",
        private val forceStatusCode: Int? = null,
        private val maxRangeBytesPerResponse: Int = Int.MAX_VALUE,
        private val overrideContentRangeTotal: Long? = null,
    ) : Dispatcher() {
        val recordedUserAgents = mutableListOf<String?>()
        val recordedMethodsAndRanges = mutableListOf<String>()

        override fun dispatch(request: RecordedRequest): MockResponse {
            recordedUserAgents += request.getHeader("User-Agent")
            recordedMethodsAndRanges += "${request.method}:${request.getHeader("Range")}"

            forceStatusCode?.let { code ->
                return MockResponse().setResponseCode(code)
            }

            if (request.method == "HEAD") {
                if (headStatusCode != 200) {
                    return MockResponse().setResponseCode(headStatusCode)
                }
                val resp =
                    MockResponse()
                        .setResponseCode(200)
                        .setHeader("Content-Length", data.size)
                if (acceptRangesHeader != null) {
                    resp.setHeader("Accept-Ranges", acceptRangesHeader)
                }
                return resp
            }

            if (ignoreRangeWith200) {
                return MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Length", data.size)
                    .setBody(Buffer().write(data))
            }

            val rangeHeader = request.getHeader("Range") ?: return MockResponse().setResponseCode(400)
            val match = Regex("""bytes=(\d+)-(\d*)""").matchEntire(rangeHeader)
                ?: return MockResponse().setResponseCode(416)
            val start = match.groupValues[1].toLong()
            val requestedEnd = match.groupValues[2].toLongOrNull() ?: (data.size - 1L)
            if (start < 0L || start >= data.size || requestedEnd < start) {
                return MockResponse()
                    .setResponseCode(416)
                    .setHeader("Content-Range", "bytes */${data.size}")
            }
            val maxEnd = minOf(requestedEnd, data.size - 1L)
            val end = minOf(maxEnd, start + maxRangeBytesPerResponse.toLong() - 1L)
            val totalForHeader = overrideContentRangeTotal ?: data.size.toLong()
            val slice = data.copyOfRange(start.toInt(), end.toInt() + 1)
            return MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Range", "bytes $start-$end/$totalForHeader")
                .setHeader("Content-Length", slice.size)
                .setBody(Buffer().write(slice))
        }
    }
}
