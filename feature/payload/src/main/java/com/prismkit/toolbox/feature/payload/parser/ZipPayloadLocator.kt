package com.prismkit.toolbox.feature.payload.parser

import com.prismkit.toolbox.feature.payload.io.RandomAccessSource
import com.prismkit.toolbox.feature.payload.io.readBytesAt
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.zip.Inflater

data class PayloadLocation(
    val payloadOffset: Long,
    val payloadSize: Long,
    val isRawPayload: Boolean,
    val otaMetadataProperties: Map<String, String> = emptyMap(),
)

class PayloadFormatException(
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

internal val CRAU_MAGIC = byteArrayOf('C'.code.toByte(), 'r'.code.toByte(), 'A'.code.toByte(), 'U'.code.toByte())

object ZipPayloadLocator {
    private const val EOCD_SIGNATURE = 0x06054b50L
    private const val ZIP64_EOCD_LOCATOR_SIGNATURE = 0x07064b50L
    private const val ZIP64_EOCD_SIGNATURE = 0x06064b50L
    private const val CENTRAL_DIR_SIGNATURE = 0x02014b50L
    private const val LOCAL_FILE_HEADER_SIGNATURE = 0x04034b50L
    private const val ZIP64_EXTRA_FIELD_ID = 0x0001

    private const val EOCD_MIN_SIZE = 22
    private const val ZIP64_LOCATOR_SIZE = 20
    private const val ZIP64_EOCD_MIN_SIZE = 56
    private const val MAX_ZIP_COMMENT = 65_535
    private const val MAX_CENTRAL_DIRECTORY_BYTES = 64L * 1024L * 1024L
    private const val MAX_METADATA_BYTES = 256L * 1024L

    private const val SENTINEL_U16 = 0xFFFF
    private const val SENTINEL_U32 = 0xFFFFFFFFL

    private const val METHOD_STORED = 0
    private const val METHOD_DEFLATED = 8

    private data class CentralDirectoryEntry(
        val name: String,
        val compressionMethod: Int,
        val compressedSize: Long,
        val uncompressedSize: Long,
        val localHeaderOffset: Long,
    )

    private data class CentralDirectoryBounds(
        val offset: Long,
        val size: Long,
    )

    fun locate(source: RandomAccessSource): PayloadLocation {
        val totalLength = source.length
        if (totalLength < 4L) {
            throw PayloadFormatException("File is too small ($totalLength bytes) to contain an OTA payload")
        }

        val headMagic = source.readBytesAt(0L, 4)
        if (headMagic.contentEquals(CRAU_MAGIC)) {
            return PayloadLocation(
                payloadOffset = 0L,
                payloadSize = totalLength,
                isRawPayload = true,
            )
        }

        if (totalLength < EOCD_MIN_SIZE.toLong()) {
            throw PayloadFormatException("File is not a valid CrAU payload or ZIP archive ($totalLength bytes)")
        }

        val tailSize = minOf(totalLength, (MAX_ZIP_COMMENT + EOCD_MIN_SIZE).toLong()).toInt()
        val tailOffset = totalLength - tailSize
        val tail = source.readBytesAt(tailOffset, tailSize)

        val eocdRelative =
            findEocdOffset(tail)
                ?: throw PayloadFormatException("Not a valid OTA ZIP archive or CrAU payload.bin (EOCD not found)")
        val cdBounds =
            resolveCentralDirectoryBounds(
                tail = tail,
                tailOffset = tailOffset,
                eocdRelative = eocdRelative,
                totalLength = totalLength,
                source = source,
            )

        val cdBytes = source.readBytesAt(cdBounds.offset, cdBounds.size.toInt())
        val entries = parseCentralDirectory(cdBytes, cdBounds.offset)

        val payloadEntry =
            entries.firstOrNull { it.name == "payload.bin" }
                ?: entries.firstOrNull { it.name.endsWith("/payload.bin") }
                ?: throw PayloadFormatException("ZIP archive does not contain payload.bin")

        if (payloadEntry.compressionMethod != METHOD_STORED) {
            throw PayloadFormatException(
                "payload.bin uses unsupported compression method ${payloadEntry.compressionMethod}; " +
                    "OTA ZIPs must store payload.bin uncompressed (STORED)",
            )
        }
        if (payloadEntry.compressedSize != payloadEntry.uncompressedSize) {
            throw PayloadFormatException(
                "STORED payload.bin has mismatched compressed (${payloadEntry.compressedSize}) " +
                    "and uncompressed (${payloadEntry.uncompressedSize}) sizes",
            )
        }

        val payloadDataOffset = resolveEntryDataOffset(source, payloadEntry, totalLength)
        val payloadSize = payloadEntry.uncompressedSize
        if (payloadSize < 24L || payloadDataOffset > totalLength - payloadSize) {
            throw PayloadFormatException(
                "payload.bin bounds invalid: offset=$payloadDataOffset, size=$payloadSize, total=$totalLength",
            )
        }

        val metadataProps =
            entries.firstOrNull { it.name == "META-INF/com/android/metadata" }
                ?.let { readOtaMetadata(source, it, totalLength) }
                ?: emptyMap()

        return PayloadLocation(
            payloadOffset = payloadDataOffset,
            payloadSize = payloadSize,
            isRawPayload = false,
            otaMetadataProperties = metadataProps,
        )
    }

    private fun resolveCentralDirectoryBounds(
        tail: ByteArray,
        tailOffset: Long,
        eocdRelative: Int,
        totalLength: Long,
        source: RandomAccessSource,
    ): CentralDirectoryBounds {
        val eocdAbsolute = tailOffset + eocdRelative
        val diskNum = u16(tail, eocdRelative + 4)
        val cdDisk = u16(tail, eocdRelative + 6)
        val eocdEntriesDisk = u16(tail, eocdRelative + 8)
        val eocdEntriesTotal = u16(tail, eocdRelative + 10)
        val eocdCdSize = u32(tail, eocdRelative + 12)
        val eocdCdOffset = u32(tail, eocdRelative + 16)

        val hasZip64Sentinel =
            diskNum == SENTINEL_U16 ||
                cdDisk == SENTINEL_U16 ||
                eocdEntriesDisk == SENTINEL_U16 ||
                eocdEntriesTotal == SENTINEL_U16 ||
                eocdCdSize == SENTINEL_U32 ||
                eocdCdOffset == SENTINEL_U32

        if (!hasZip64Sentinel && (diskNum != 0 || cdDisk != 0)) {
            throw PayloadFormatException("Multi-disk ZIP archives are not supported")
        }

        var cdSize = eocdCdSize
        var cdOffset = eocdCdOffset

        val locatorOffset = eocdAbsolute - ZIP64_LOCATOR_SIZE
        if (locatorOffset < 0L) {
            if (hasZip64Sentinel) {
                throw PayloadFormatException("Zip64 sentinels found without space for Zip64 EOCD locator")
            }
        } else {
            val locator = readTailOrSource(source, tail, tailOffset, locatorOffset, ZIP64_LOCATOR_SIZE)
            if (u32(locator, 0) == ZIP64_EOCD_LOCATOR_SIGNATURE) {
                if (u32(locator, 4) != 0L || u32(locator, 16) > 1L) {
                    throw PayloadFormatException("Multi-disk Zip64 archives are not supported")
                }
                val zip64EocdOffset = i64(locator, 8)
                if (zip64EocdOffset < 0L || zip64EocdOffset > locatorOffset - ZIP64_EOCD_MIN_SIZE) {
                    throw PayloadFormatException("Invalid Zip64 EOCD offset: $zip64EocdOffset")
                }
                val zip64Eocd = source.readBytesAt(zip64EocdOffset, ZIP64_EOCD_MIN_SIZE)
                if (u32(zip64Eocd, 0) != ZIP64_EOCD_SIGNATURE) {
                    throw PayloadFormatException("Invalid Zip64 EOCD signature at $zip64EocdOffset")
                }
                if (u32(zip64Eocd, 16) != 0L || u32(zip64Eocd, 20) != 0L) {
                    throw PayloadFormatException("Multi-disk Zip64 archives are not supported")
                }
                val z64Entries = i64(zip64Eocd, 32)
                val z64CdSize = i64(zip64Eocd, 40)
                val z64CdOffset = i64(zip64Eocd, 48)
                if (z64Entries < 0L || z64CdSize < 0L || z64CdOffset < 0L) {
                    throw PayloadFormatException("Negative Zip64 Central Directory values")
                }
                cdSize = z64CdSize
                cdOffset = z64CdOffset
            } else if (hasZip64Sentinel) {
                throw PayloadFormatException("Zip64 sentinels found without Zip64 EOCD locator")
            }
        }

        if (cdSize <= 0L || cdSize > MAX_CENTRAL_DIRECTORY_BYTES) {
            throw PayloadFormatException("ZIP Central Directory size out of bounds: $cdSize")
        }
        if (cdOffset < 0L || cdOffset > totalLength - cdSize) {
            throw PayloadFormatException("ZIP Central Directory offset out of bounds: offset=$cdOffset, size=$cdSize")
        }
        return CentralDirectoryBounds(offset = cdOffset, size = cdSize)
    }

    private fun readTailOrSource(
        source: RandomAccessSource,
        tail: ByteArray,
        tailOffset: Long,
        offset: Long,
        size: Int,
    ): ByteArray {
        val rel = offset - tailOffset
        return if (rel >= 0L && rel + size <= tail.size) {
            tail.copyOfRange(rel.toInt(), rel.toInt() + size)
        } else {
            source.readBytesAt(offset, size)
        }
    }

    private fun findEocdOffset(tail: ByteArray): Int? {
        for (pos in (tail.size - EOCD_MIN_SIZE) downTo 0) {
            if (u32(tail, pos) == EOCD_SIGNATURE) {
                val commentLength = u16(tail, pos + 20)
                if (pos + EOCD_MIN_SIZE + commentLength == tail.size) {
                    return pos
                }
            }
        }
        return null
    }

    private fun parseCentralDirectory(
        cd: ByteArray,
        cdBaseOffset: Long,
    ): List<CentralDirectoryEntry> {
        val result = ArrayList<CentralDirectoryEntry>()
        var cursor = 0
        while (cursor < cd.size) {
            if (cursor + 46 > cd.size) {
                throw PayloadFormatException("Truncated Central Directory entry at ${cdBaseOffset + cursor}")
            }
            if (u32(cd, cursor) != CENTRAL_DIR_SIGNATURE) {
                throw PayloadFormatException("Invalid Central Directory entry signature at ${cdBaseOffset + cursor}")
            }
            val method = u16(cd, cursor + 10)
            val compressedSize32 = u32(cd, cursor + 20)
            val uncompressedSize32 = u32(cd, cursor + 24)
            val nameLen = u16(cd, cursor + 28)
            val extraLen = u16(cd, cursor + 30)
            val commentLen = u16(cd, cursor + 32)
            val diskStart16 = u16(cd, cursor + 34)
            val localHeaderOffset32 = u32(cd, cursor + 42)

            val entryTotalSize = 46 + nameLen + extraLen + commentLen
            if (cursor + entryTotalSize > cd.size) {
                throw PayloadFormatException("Central Directory entry overflows bounds at ${cdBaseOffset + cursor}")
            }

            val nameStart = cursor + 46
            val extraStart = nameStart + nameLen
            val extraEnd = extraStart + extraLen
            val name = String(cd, nameStart, nameLen, StandardCharsets.UTF_8)

            var compressedSize = compressedSize32
            var uncompressedSize = uncompressedSize32
            var localHeaderOffset = localHeaderOffset32

            val needUncomp = uncompressedSize32 == SENTINEL_U32
            val needComp = compressedSize32 == SENTINEL_U32
            val needOffset = localHeaderOffset32 == SENTINEL_U32
            if (needUncomp || needComp || needOffset || diskStart16 == SENTINEL_U16) {
                val z64 = parseZip64ExtraField(cd, extraStart, extraEnd, needUncomp, needComp, needOffset)
                if (z64 != null) {
                    z64.uncompressedSize?.let { uncompressedSize = it }
                    z64.compressedSize?.let { compressedSize = it }
                    z64.localHeaderOffset?.let { localHeaderOffset = it }
                } else if (needUncomp || needComp || needOffset) {
                    throw PayloadFormatException("Missing Zip64 extra field for entry $name")
                }
            }

            if (compressedSize < 0L || uncompressedSize < 0L || localHeaderOffset < 0L) {
                throw PayloadFormatException("Negative or overflowing Zip64 size/offset for entry $name")
            }

            result +=
                CentralDirectoryEntry(
                    name = name,
                    compressionMethod = method,
                    compressedSize = compressedSize,
                    uncompressedSize = uncompressedSize,
                    localHeaderOffset = localHeaderOffset,
                )
            cursor += entryTotalSize
        }
        return result
    }

    private data class Zip64ExtraValues(
        val uncompressedSize: Long?,
        val compressedSize: Long?,
        val localHeaderOffset: Long?,
    )

    private fun parseZip64ExtraField(
        cd: ByteArray,
        extraStart: Int,
        extraEnd: Int,
        needUncompressed: Boolean,
        needCompressed: Boolean,
        needOffset: Boolean,
    ): Zip64ExtraValues? {
        var pos = extraStart
        while (pos + 4 <= extraEnd) {
            val fieldId = u16(cd, pos)
            val fieldSize = u16(cd, pos + 2)
            val dataStart = pos + 4
            val dataEnd = dataStart + fieldSize
            if (dataEnd > extraEnd) break
            if (fieldId == ZIP64_EXTRA_FIELD_ID) {
                val neededFields = booleanArrayOf(needUncompressed, needCompressed, needOffset)
                val parsed = arrayOfNulls<Long>(3)
                var zPos = dataStart
                for (i in neededFields.indices) {
                    if (!neededFields[i]) continue
                    if (zPos + 8 > dataEnd) return null
                    parsed[i] = i64(cd, zPos)
                    zPos += 8
                }
                return Zip64ExtraValues(
                    uncompressedSize = parsed[0],
                    compressedSize = parsed[1],
                    localHeaderOffset = parsed[2],
                )
            }
            pos = dataEnd
        }
        return null
    }

    private fun resolveEntryDataOffset(
        source: RandomAccessSource,
        entry: CentralDirectoryEntry,
        totalLength: Long,
    ): Long {
        if (entry.localHeaderOffset < 0L || entry.localHeaderOffset > totalLength - 30L) {
            throw PayloadFormatException("Local File Header offset out of bounds for ${entry.name}")
        }
        val lfh = source.readBytesAt(entry.localHeaderOffset, 30)
        if (u32(lfh, 0) != LOCAL_FILE_HEADER_SIGNATURE) {
            throw PayloadFormatException("Invalid Local File Header signature for ${entry.name}")
        }
        val lfhNameLen = u16(lfh, 26)
        val lfhExtraLen = u16(lfh, 28)
        val dataOffset = entry.localHeaderOffset + 30L + lfhNameLen + lfhExtraLen
        if (dataOffset < 0L || dataOffset > totalLength) {
            throw PayloadFormatException("Computed data offset out of bounds for ${entry.name}")
        }
        return dataOffset
    }

    private fun readOtaMetadata(
        source: RandomAccessSource,
        entry: CentralDirectoryEntry,
        totalLength: Long,
    ): Map<String, String> =
        runCatching {
            if (entry.compressedSize <= 0L || entry.compressedSize > MAX_METADATA_BYTES) {
                return@runCatching emptyMap()
            }
            val dataOffset = resolveEntryDataOffset(source, entry, totalLength)
            if (dataOffset > totalLength - entry.compressedSize) {
                return@runCatching emptyMap()
            }
            val rawBytes = source.readBytesAt(dataOffset, entry.compressedSize.toInt())
            val plainBytes =
                when (entry.compressionMethod) {
                    METHOD_STORED -> rawBytes
                    METHOD_DEFLATED -> inflateBounded(rawBytes, MAX_METADATA_BYTES.toInt())
                    else -> return@runCatching emptyMap()
                }
            val text = String(plainBytes, StandardCharsets.UTF_8)
            buildMap {
                text.lineSequence().forEach { line ->
                    val trimmed = line.trim()
                    if (trimmed.isNotEmpty() && !trimmed.startsWith("#")) {
                        val eqIdx = trimmed.indexOf('=')
                        if (eqIdx > 0) {
                            put(trimmed.substring(0, eqIdx).trim(), trimmed.substring(eqIdx + 1).trim())
                        }
                    }
                }
            }
        }.getOrDefault(emptyMap())

    private fun inflateBounded(
        compressed: ByteArray,
        maxOutputBytes: Int,
    ): ByteArray {
        val inflater = Inflater(true)
        return try {
            inflater.setInput(compressed)
            val out = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            while (!inflater.finished()) {
                val count = inflater.inflate(buf)
                if (count == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                } else {
                    if (out.size() + count > maxOutputBytes) {
                        throw PayloadFormatException("Decompressed OTA metadata exceeds $maxOutputBytes bytes")
                    }
                    out.write(buf, 0, count)
                }
            }
            out.toByteArray()
        } finally {
            inflater.end()
        }
    }

    private fun u16(
        bytes: ByteArray,
        offset: Int,
    ): Int = (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun u32(
        bytes: ByteArray,
        offset: Int,
    ): Long =
        (bytes[offset].toLong() and 0xFFL) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFFL) shl 24)

    private fun i64(
        bytes: ByteArray,
        offset: Int,
    ): Long = u32(bytes, offset) or (u32(bytes, offset + 4) shl 32)
}
