package com.prismkit.toolbox.otaproto

import com.google.protobuf.ByteString
import com.google.protobuf.InvalidProtocolBufferException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateMetadataProtoTest {
    @Test
    fun roundTripsDeltaArchiveManifestWithZstdOpAndMetadataMessages() {
        val fakeHash = ByteString.copyFrom(ByteArray(32) { it.toByte() })
        val sigBytes = ByteString.copyFrom(byteArrayOf(1, 2, 3, 4))
        val manifest =
            deltaArchiveManifest {
                blockSize = 4096
                minorVersion = 0
                securityPatchLevel = "2026-11-05"
                dynamicPartitionMetadata =
                    dynamicPartitionMetadata {
                        snapshotEnabled = true
                        vabcEnabled = true
                        vabcCompressionParam = "zstd"
                        groups +=
                            dynamicPartitionGroup {
                                name = "qti_dynamic_partitions"
                                size = 4_294_967_296L
                                partitionNames += "system"
                            }
                    }
                apexInfo +=
                    apexInfo {
                        packageName = "com.android.art"
                        version = 35L
                        isCompressed = false
                    }
                partitions +=
                    partitionUpdate {
                        partitionName = "boot"
                        newPartitionSignature +=
                            SignaturesKt.signature {
                                data = sigBytes
                                unpaddedSignatureSize = 4
                            }
                        newPartitionInfo =
                            partitionInfo {
                                size = 8192L
                                hash = fakeHash
                            }
                        operations +=
                            installOperation {
                                type = InstallOperation.Type.REPLACE_ZSTD
                                dataOffset = 0L
                                dataLength = 128L
                                dataSha256Hash = fakeHash
                                dstExtents +=
                                    extent {
                                        startBlock = 0L
                                        numBlocks = 1L
                                    }
                                dstExtents +=
                                    extent {
                                        startBlock = 1L
                                        numBlocks = 1L
                                    }
                                dstLength = 8192L
                            }
                    }
            }

        val parsed = DeltaArchiveManifest.parseFrom(manifest.toByteArray())
        assertEquals(4096, parsed.blockSize)
        assertEquals(0, parsed.minorVersion)
        assertEquals("2026-11-05", parsed.securityPatchLevel)
        assertEquals(1, parsed.partitionsCount)
        assertTrue(parsed.dynamicPartitionMetadata.vabcEnabled)
        assertEquals("com.android.art", parsed.getApexInfo(0).packageName)

        val boot = parsed.getPartitions(0)
        assertEquals("boot", boot.partitionName)
        assertEquals(8192L, boot.newPartitionInfo.size)
        assertTrue(fakeHash == boot.newPartitionInfo.hash)
        assertEquals(2, boot.getOperations(0).dstExtentsCount)
        assertEquals(InstallOperation.Type.REPLACE_ZSTD, boot.getOperations(0).type)
        assertEquals(14, InstallOperation.Type.REPLACE_ZSTD_VALUE)
    }

    @Test
    fun proto2DefaultsApplyWhenFieldsOmitted() {
        val empty = DeltaArchiveManifest.parseFrom(ByteArray(0))
        assertFalse(empty.hasBlockSize())
        assertEquals(4096, empty.blockSize)
        assertEquals(0, empty.minorVersion)
    }

    @Test(expected = InvalidProtocolBufferException::class)
    fun throwsOnCorruptProtobufBytes() {
        DeltaArchiveManifest.parseFrom(byteArrayOf(0x0A, 0x7F, 0x01))
    }
}
