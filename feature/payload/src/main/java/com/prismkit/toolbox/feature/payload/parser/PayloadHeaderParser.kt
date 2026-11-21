package com.prismkit.toolbox.feature.payload.parser

import com.google.protobuf.InvalidProtocolBufferException
import com.prismkit.toolbox.feature.payload.io.RandomAccessSource
import com.prismkit.toolbox.feature.payload.io.readBytesAt
import com.prismkit.toolbox.otaproto.DeltaArchiveManifest
import com.prismkit.toolbox.otaproto.InstallOperation
import com.prismkit.toolbox.otaproto.PartitionUpdate
import java.util.Locale

data class OtaMetadata(
    val fileName: String,
    val sourceSizeBytes: Long,
    val payloadSizeBytes: Long,
    val blockSize: Long,
    val minorVersion: Int,
    val isIncremental: Boolean,
    val securityPatchLevel: String?,
    val buildFingerprint: String?,
    val deviceCodename: String?,
    val payloadDataOffset: Long,
    val partitionCount: Int,
)

data class PartitionEntry(
    val name: String,
    val safeNameValid: Boolean,
    val sizeBytes: Long,
    val hasExplicitSize: Boolean,
    val expectedSha256Hex: String?,
    val operationCount: Int,
    val compressionTypes: List<String>,
    val hasUnsupportedOps: Boolean,
    val partitionUpdate: PartitionUpdate,
)

data class ParsedOtaPayload(
    val metadata: OtaMetadata,
    val partitions: List<PartitionEntry>,
)

object PartitionNameSanitizer {
    val SAFE_NAME_REGEX = Regex("^[a-zA-Z0-9._-]+$")

    fun isSafePartitionName(name: String): Boolean =
        name.isNotEmpty() &&
            name != "." &&
            name != ".." &&
            !name.contains("..") &&
            !name.contains('/') &&
            !name.contains('\\') &&
            SAFE_NAME_REGEX.matches(name)

    fun requireSafePartitionName(name: String): String {
        if (!isSafePartitionName(name)) {
            throw IllegalArgumentException("Unsafe partition name rejected: '$name'")
        }
        return name
    }
}

object PayloadHeaderParser {
    private const val HEADER_SIZE = 24
    private const val MAX_MANIFEST_BYTES = 64L * 1024L * 1024L
    private const val MAX_METADATA_SIGNATURE_BYTES = 16L * 1024L * 1024L

    private val SUPPORTED_OP_TYPES =
        setOf(
            InstallOperation.Type.REPLACE,
            InstallOperation.Type.REPLACE_BZ,
            InstallOperation.Type.REPLACE_XZ,
            InstallOperation.Type.REPLACE_ZSTD,
            InstallOperation.Type.ZERO,
            InstallOperation.Type.DISCARD,
        )

    private data class DecodedManifestHeader(
        val manifest: DeltaArchiveManifest,
        val dataSectionOffset: Long,
    )

    fun parse(
        source: RandomAccessSource,
        fileName: String,
    ): ParsedOtaPayload {
        val location = ZipPayloadLocator.locate(source)
        val decoded = readAndValidateManifest(source, location)
        val manifest = decoded.manifest
        val blockSize =
            if (manifest.hasBlockSize()) {
                if (manifest.blockSize <= 0) {
                    throw PayloadFormatException("Invalid block_size in manifest: ${manifest.blockSize}")
                }
                manifest.blockSize.toLong()
            } else {
                4096L
            }
        val minorVersion = if (manifest.hasMinorVersion()) manifest.minorVersion else 0
        val partitions = manifest.partitionsList.map { toPartitionEntry(it, blockSize) }
        val securityPatch =
            manifest.securityPatchLevel.takeIf { it.isNotBlank() }
                ?: location.otaMetadataProperties["post-security-patch-level"]?.takeIf { it.isNotBlank() }

        val metadata =
            OtaMetadata(
                fileName = fileName,
                sourceSizeBytes = source.length,
                payloadSizeBytes = location.payloadSize,
                blockSize = blockSize,
                minorVersion = minorVersion,
                isIncremental = minorVersion != 0,
                securityPatchLevel = securityPatch,
                buildFingerprint = location.otaMetadataProperties["post-build"]?.takeIf { it.isNotBlank() },
                deviceCodename = location.otaMetadataProperties["pre-device"]?.takeIf { it.isNotBlank() },
                payloadDataOffset = decoded.dataSectionOffset,
                partitionCount = partitions.size,
            )

        return ParsedOtaPayload(
            metadata = metadata,
            partitions = partitions,
        )
    }

    private fun readAndValidateManifest(
        source: RandomAccessSource,
        location: PayloadLocation,
    ): DecodedManifestHeader {
        if (location.payloadSize < HEADER_SIZE) {
            throw PayloadFormatException("payload.bin is truncated (${location.payloadSize} bytes)")
        }

        val header = source.readBytesAt(location.payloadOffset, HEADER_SIZE)
        if (!header.copyOfRange(0, 4).contentEquals(CRAU_MAGIC)) {
            throw PayloadFormatException("Invalid payload.bin magic (expected CrAU)")
        }

        val majorVersion = beU64(header, 4)
        if (majorVersion != 2L) {
            throw PayloadFormatException("Unsupported CrAU payload version $majorVersion (only version 2 is supported)")
        }

        val manifestSize = beU64(header, 12)
        if (manifestSize <= 0L || manifestSize > MAX_MANIFEST_BYTES) {
            throw PayloadFormatException("Invalid DeltaArchiveManifest size: $manifestSize")
        }

        val metadataSignatureSize = beU32(header, 20)
        if (metadataSignatureSize < 0L || metadataSignatureSize > MAX_METADATA_SIGNATURE_BYTES) {
            throw PayloadFormatException("Invalid metadata signature size: $metadataSignatureSize")
        }

        val totalHeaderAndManifest = HEADER_SIZE.toLong() + manifestSize + metadataSignatureSize
        if (totalHeaderAndManifest > location.payloadSize) {
            throw PayloadFormatException(
                "Manifest + metadata signature ($totalHeaderAndManifest) exceeds payload size (${location.payloadSize})",
            )
        }

        val manifestBytes = source.readBytesAt(location.payloadOffset + HEADER_SIZE, manifestSize.toInt())
        val manifest =
            try {
                DeltaArchiveManifest.parseFrom(manifestBytes)
            } catch (e: InvalidProtocolBufferException) {
                throw PayloadFormatException("Failed to decode DeltaArchiveManifest protobuf", e)
            }

        return DecodedManifestHeader(
            manifest = manifest,
            dataSectionOffset = location.payloadOffset + totalHeaderAndManifest,
        )
    }

    private fun toPartitionEntry(
        part: PartitionUpdate,
        blockSize: Long,
    ): PartitionEntry {
        val partName = part.partitionName
        val hasExplicitSize = part.hasNewPartitionInfo() && part.newPartitionInfo.hasSize()
        val sizeBytes =
            if (hasExplicitSize) {
                val explicitSize = part.newPartitionInfo.size
                if (explicitSize < 0L) {
                    throw PayloadFormatException("Negative partition size ($explicitSize) for '$partName'")
                }
                explicitSize
            } else {
                estimateSizeFromExtents(part, blockSize)
            }
        val expectedHashHex =
            if (part.hasNewPartitionInfo() && part.newPartitionInfo.hasHash() && !part.newPartitionInfo.hash.isEmpty) {
                part.newPartitionInfo.hash.toByteArray().toHexString()
            } else {
                null
            }
        return PartitionEntry(
            name = partName,
            safeNameValid = PartitionNameSanitizer.isSafePartitionName(partName),
            sizeBytes = sizeBytes,
            hasExplicitSize = hasExplicitSize,
            expectedSha256Hex = expectedHashHex,
            operationCount = part.operationsCount,
            compressionTypes = part.operationsList.map { opLabel(it.type) }.distinct(),
            hasUnsupportedOps = part.operationsList.any { !SUPPORTED_OP_TYPES.contains(it.type) },
            partitionUpdate = part,
        )
    }

    private fun opLabel(type: InstallOperation.Type): String =
        when (type) {
            InstallOperation.Type.REPLACE -> "RAW"
            InstallOperation.Type.REPLACE_BZ -> "BZ2"
            InstallOperation.Type.REPLACE_XZ -> "XZ"
            InstallOperation.Type.REPLACE_ZSTD -> "ZSTD"
            InstallOperation.Type.ZERO, InstallOperation.Type.DISCARD -> "ZERO"
            else -> type.name
        }

    private fun estimateSizeFromExtents(
        partition: PartitionUpdate,
        blockSize: Long,
    ): Long {
        var maxEndBlock = 0L
        for (op in partition.operationsList) {
            for (extent in op.dstExtentsList) {
                if (extent.startBlock < 0L || extent.numBlocks < 0L) {
                    throw PayloadFormatException("Negative extent block values in '${partition.partitionName}'")
                }
                val endBlock =
                    try {
                        Math.addExact(extent.startBlock, extent.numBlocks)
                    } catch (e: ArithmeticException) {
                        throw PayloadFormatException("Extent block sum overflows in '${partition.partitionName}'", e)
                    }
                if (endBlock > maxEndBlock) maxEndBlock = endBlock
            }
        }
        return try {
            Math.multiplyExact(maxEndBlock, blockSize)
        } catch (e: ArithmeticException) {
            throw PayloadFormatException("Estimated partition size overflows in '${partition.partitionName}'", e)
        }
    }

    private fun beU32(
        bytes: ByteArray,
        offset: Int,
    ): Long =
        ((bytes[offset].toLong() and 0xFFL) shl 24) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 8) or
            (bytes[offset + 3].toLong() and 0xFFL)

    private fun beU64(
        bytes: ByteArray,
        offset: Int,
    ): Long {
        val high = beU32(bytes, offset)
        val low = beU32(bytes, offset + 4)
        return (high shl 32) or low
    }
}

internal fun ByteArray.toHexString(): String =
    joinToString(separator = "") { b -> String.format(Locale.US, "%02x", b.toInt() and 0xFF) }
