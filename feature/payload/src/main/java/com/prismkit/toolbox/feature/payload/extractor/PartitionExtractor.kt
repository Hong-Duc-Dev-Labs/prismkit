package com.prismkit.toolbox.feature.payload.extractor

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.documentfile.provider.DocumentFile
import com.github.luben.zstd.ZstdInputStream
import com.prismkit.toolbox.feature.payload.io.RandomAccessSource
import com.prismkit.toolbox.feature.payload.parser.PartitionEntry
import com.prismkit.toolbox.feature.payload.parser.PartitionNameSanitizer
import com.prismkit.toolbox.feature.payload.parser.PayloadFormatException
import com.prismkit.toolbox.feature.payload.parser.toHexString
import com.prismkit.toolbox.otaproto.InstallOperation
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.FileDescriptor
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.tukaani.xz.XZInputStream

const val STREAM_BUFFER_SIZE = 256 * 1024

data class OutputLocation(
    val displayPath: String,
    val file: File? = null,
    val contentUriString: String? = null,
)

data class PartitionProgress(
    val partitionName: String,
    val bytesWritten: Long,
    val totalBytes: Long,
    val completedOperations: Int,
    val totalOperations: Int,
) {
    val fraction: Float
        get() =
            if (totalBytes > 0L) {
                (bytesWritten.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
            } else if (totalOperations > 0) {
                (completedOperations.toFloat() / totalOperations.toFloat()).coerceIn(0f, 1f)
            } else {
                0f
            }
}

data class PartitionDumpResult(
    val partitionName: String,
    val outputLocation: OutputLocation,
    val sizeBytes: Long,
    val sha256Hex: String,
    val verified: Boolean,
)

class PayloadHashMismatchException(
    message: String,
) : IOException(message)

interface PartitionOutputHandle : Closeable {
    fun writeAt(
        offset: Long,
        data: ByteArray,
        dataOffset: Int,
        length: Int,
    )

    fun readAt(
        offset: Long,
        buffer: ByteArray,
        length: Int,
    ): Int

    fun truncateOrExtend(size: Long)

    fun finalize(): OutputLocation

    fun abortAndDelete()
}

interface PartitionOutputFactory {
    fun openPart(
        safePartitionName: String,
        expectedSize: Long,
    ): PartitionOutputHandle
}

class FilePartitionOutputFactory(
    private val targetDir: File,
) : PartitionOutputFactory {
    override fun openPart(
        safePartitionName: String,
        expectedSize: Long,
    ): PartitionOutputHandle {
        val validName = PartitionNameSanitizer.requireSafePartitionName(safePartitionName)
        if (!targetDir.exists() && !targetDir.mkdirs()) {
            throw IOException("Failed to create payload output directory: ${targetDir.absolutePath}")
        }
        val baseDir = targetDir.canonicalFile
        val partFile = File(baseDir, "$validName.img.part").canonicalFile
        val finalFile = File(baseDir, "$validName.img").canonicalFile
        if (partFile.parentFile != baseDir || finalFile.parentFile != baseDir) {
            throw IllegalArgumentException("Resolved path escaped target directory for '$validName'")
        }
        if (partFile.exists()) {
            partFile.delete()
        }
        return FilePartitionOutputHandle(partFile = partFile, finalFile = finalFile)
    }

    private class FilePartitionOutputHandle(
        private val partFile: File,
        private val finalFile: File,
    ) : PartitionOutputHandle {
        private val raf = RandomAccessFile(partFile, "rw")
        private val channel = raf.channel

        override fun writeAt(
            offset: Long,
            data: ByteArray,
            dataOffset: Int,
            length: Int,
        ) {
            if (length == 0) return
            val buf = ByteBuffer.wrap(data, dataOffset, length)
            var pos = offset
            while (buf.hasRemaining()) {
                pos += channel.write(buf, pos)
            }
        }

        override fun readAt(
            offset: Long,
            buffer: ByteArray,
            length: Int,
        ): Int {
            if (length == 0) return 0
            val buf = ByteBuffer.wrap(buffer, 0, length)
            var pos = offset
            var total = 0
            while (buf.hasRemaining()) {
                val n = channel.read(buf, pos)
                if (n <= 0) break
                pos += n
                total += n
            }
            return if (total == 0) -1 else total
        }

        override fun truncateOrExtend(size: Long) {
            val actualSize = channel.size()
            if (actualSize > size) {
                channel.truncate(size)
            } else if (actualSize < size && size > 0L) {
                channel.write(ByteBuffer.wrap(byteArrayOf(0)), size - 1L)
            }
        }

        override fun finalize(): OutputLocation {
            channel.force(true)
            close()
            if (finalFile.exists() && !finalFile.delete()) {
                throw IOException("Could not replace existing output file ${finalFile.name}")
            }
            if (!partFile.renameTo(finalFile)) {
                partFile.inputStream().use { input ->
                    finalFile.outputStream().use { output ->
                        input.copyTo(output, STREAM_BUFFER_SIZE)
                    }
                }
                partFile.delete()
            }
            return OutputLocation(
                displayPath = finalFile.absolutePath,
                file = finalFile,
            )
        }

        override fun abortAndDelete() {
            runCatching { close() }
            runCatching { partFile.delete() }
        }

        override fun close() {
            runCatching { channel.close() }
            runCatching { raf.close() }
        }
    }
}

private abstract class FdPartitionOutputHandle(
    protected val pfd: ParcelFileDescriptor,
) : PartitionOutputHandle {
    private val fdOps = FdRandomAccessSupport(pfd.fileDescriptor)

    override fun writeAt(
        offset: Long,
        data: ByteArray,
        dataOffset: Int,
        length: Int,
    ) = fdOps.writeAt(offset, data, dataOffset, length)

    override fun readAt(
        offset: Long,
        buffer: ByteArray,
        length: Int,
    ): Int = fdOps.readAt(offset, buffer, length)

    override fun truncateOrExtend(size: Long) = fdOps.truncateOrExtend(size)

    protected fun syncAndClose() {
        runCatching { pfd.fileDescriptor.sync() }
        close()
    }

    override fun close() {
        runCatching { pfd.close() }
    }
}

class SafTreePartitionOutputFactory(
    private val context: Context,
    private val treeUri: Uri,
) : PartitionOutputFactory {
    override fun openPart(
        safePartitionName: String,
        expectedSize: Long,
    ): PartitionOutputHandle {
        val validName = PartitionNameSanitizer.requireSafePartitionName(safePartitionName)
        val rootDir =
            DocumentFile.fromTreeUri(context, treeUri)
                ?: throw IOException("Selected SAF folder is unavailable")
        if (!rootDir.canWrite()) {
            throw IOException("Selected SAF folder is not writable")
        }
        val partName = "$validName.img.part"
        rootDir.findFile(partName)?.delete()
        val partDoc =
            rootDir.createFile("application/octet-stream", partName)
                ?: throw IOException("Failed to create $partName in selected folder")
        val pfd =
            try {
                context.contentResolver.openFileDescriptor(partDoc.uri, "rw")
                    ?: throw IOException("Failed to open seekable descriptor for $partName")
            } catch (t: Throwable) {
                runCatching { partDoc.delete() }
                throw t
            }
        return SafPartitionOutputHandle(
            rootDir = rootDir,
            partDoc = partDoc,
            finalName = "$validName.img",
            pfd = pfd,
        )
    }

    private class SafPartitionOutputHandle(
        private val rootDir: DocumentFile,
        private val partDoc: DocumentFile,
        private val finalName: String,
        pfd: ParcelFileDescriptor,
    ) : FdPartitionOutputHandle(pfd) {
        override fun finalize(): OutputLocation {
            syncAndClose()
            rootDir.findFile(finalName)?.delete()
            val renamed = runCatching { partDoc.renameTo(finalName) }.getOrDefault(false)
            val finalDoc =
                if (renamed) {
                    partDoc
                } else {
                    rootDir.findFile(finalName)
                        ?: throw IOException("Failed to rename ${partDoc.name ?: "$finalName.part"} to $finalName")
                }
            val displayFolder = rootDir.name ?: "SAF"
            return OutputLocation(
                displayPath = "$displayFolder/${finalDoc.name ?: finalName}",
                contentUriString = finalDoc.uri.toString(),
            )
        }

        override fun abortAndDelete() {
            runCatching { close() }
            runCatching { partDoc.delete() }
        }
    }
}

class MediaStoreDownloadsOutputFactory(
    private val context: Context,
) : PartitionOutputFactory {
    override fun openPart(
        safePartitionName: String,
        expectedSize: Long,
    ): PartitionOutputHandle {
        val validName = PartitionNameSanitizer.requireSafePartitionName(safePartitionName)
        val resolver = context.contentResolver
        val relativePath = "${Environment.DIRECTORY_DOWNLOADS}/PrismKit/Payloads"
        val partDisplayName = "$validName.img.part"
        val values =
            ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, partDisplayName)
                put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
                put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
        val itemUri =
            runCatching {
                resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            }.getOrNull()
                ?: return FilePartitionOutputFactory(
                    File(
                        context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir,
                        "PrismKit/Payloads",
                    ),
                ).openPart(validName, expectedSize)

        val pfd =
            try {
                resolver.openFileDescriptor(itemUri, "rw")
                    ?: throw IOException("MediaStore failed to open seekable descriptor for $partDisplayName")
            } catch (t: Throwable) {
                runCatching { resolver.delete(itemUri, null, null) }
                throw t
            }
        return MediaStoreOutputHandle(
            context = context,
            itemUri = itemUri,
            finalName = "$validName.img",
            relativePath = relativePath,
            pfd = pfd,
        )
    }

    private class MediaStoreOutputHandle(
        private val context: Context,
        private val itemUri: Uri,
        private val finalName: String,
        private val relativePath: String,
        pfd: ParcelFileDescriptor,
    ) : FdPartitionOutputHandle(pfd) {
        override fun finalize(): OutputLocation {
            syncAndClose()
            val resolver = context.contentResolver
            runCatching {
                resolver.delete(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    "${MediaStore.Downloads.DISPLAY_NAME} = ? AND " +
                        "(${MediaStore.Downloads.RELATIVE_PATH} = ? OR ${MediaStore.Downloads.RELATIVE_PATH} = ?)",
                    arrayOf(finalName, "$relativePath/", relativePath),
                )
            }
            val publishValues =
                ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, finalName)
                    put(MediaStore.Downloads.IS_PENDING, 0)
                }
            resolver.update(itemUri, publishValues, null, null)
            val resolvedName =
                runCatching {
                    resolver.query(
                        itemUri,
                        arrayOf(MediaStore.Downloads.DISPLAY_NAME),
                        null,
                        null,
                        null,
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) cursor.getString(0) else null
                    }
                }.getOrNull()?.takeIf { it.isNotBlank() } ?: finalName
            return OutputLocation(
                displayPath = "$relativePath/$resolvedName",
                contentUriString = itemUri.toString(),
            )
        }

        override fun abortAndDelete() {
            runCatching { close() }
            runCatching { context.contentResolver.delete(itemUri, null, null) }
        }
    }
}

private class FdRandomAccessSupport(
    private val fd: FileDescriptor,
) {
    fun writeAt(
        offset: Long,
        data: ByteArray,
        dataOffset: Int,
        length: Int,
    ) {
        if (length == 0) return
        val buf = ByteBuffer.wrap(data, dataOffset, length)
        var pos = offset
        while (buf.hasRemaining()) {
            try {
                val written = Os.pwrite(fd, buf, pos)
                if (written <= 0) throw IOException("Zero bytes written via pwrite at $pos")
                pos += written
            } catch (e: ErrnoException) {
                if (e.errno == OsConstants.ESPIPE) {
                    throw IOException("Output destination is not seekable", e)
                }
                throw IOException("Failed writing payload output at offset $pos: ${e.message}", e)
            }
        }
    }

    fun readAt(
        offset: Long,
        buffer: ByteArray,
        length: Int,
    ): Int {
        if (length == 0) return 0
        val buf = ByteBuffer.wrap(buffer, 0, length)
        var pos = offset
        var total = 0
        while (buf.hasRemaining()) {
            try {
                val n = Os.pread(fd, buf, pos)
                if (n <= 0) break
                pos += n
                total += n
            } catch (e: ErrnoException) {
                throw IOException("Failed reading payload output at offset $pos: ${e.message}", e)
            }
        }
        return if (total == 0) -1 else total
    }

    fun truncateOrExtend(size: Long) {
        try {
            val currentSize = Os.fstat(fd).st_size
            if (currentSize == size) return
            try {
                Os.ftruncate(fd, size)
            } catch (e: ErrnoException) {
                if (currentSize < size && size > 0L) {
                    writeAt(size - 1L, byteArrayOf(0), 0, 1)
                } else {
                    throw IOException("Failed truncating output file from $currentSize to $size: ${e.message}", e)
                }
            }
        } catch (e: ErrnoException) {
            throw IOException("Failed sizing output file to $size: ${e.message}", e)
        }
    }
}

internal class BoundedRandomAccessInputStream(
    private val source: RandomAccessSource,
    startOffset: Long,
    totalLength: Long,
    private val expectedSha256: ByteArray?,
) : InputStream() {
    private var currentOffset = startOffset
    private var remaining = totalLength
    private val digest = if (expectedSha256 != null) MessageDigest.getInstance("SHA-256") else null
    private var hashVerified = expectedSha256 == null
    private val singleByte = ByteArray(1)

    override fun read(): Int {
        val n = read(singleByte, 0, 1)
        return if (n < 0) -1 else singleByte[0].toInt() and 0xFF
    }

    override fun read(
        b: ByteArray,
        off: Int,
        len: Int,
    ): Int {
        if (len == 0) return 0
        if (remaining <= 0L) {
            verifyHashIfReady()
            return -1
        }
        val toRead = minOf(len.toLong(), remaining).toInt()
        val read = source.readAt(currentOffset, b, off, toRead)
        if (read <= 0) {
            throw EOFException("Unexpected EOF reading operation blob at offset $currentOffset (remaining=$remaining)")
        }
        digest?.update(b, off, read)
        currentOffset += read
        remaining -= read
        if (remaining == 0L) {
            verifyHashIfReady()
        }
        return read
    }

    fun drainAndVerifyHash() {
        if (digest == null) return
        if (remaining > 0L) {
            val scratch = ByteArray(minOf(remaining, 16 * 1024L).toInt())
            while (remaining > 0L) {
                val n = read(scratch, 0, minOf(scratch.size.toLong(), remaining).toInt())
                if (n < 0) break
            }
        }
        verifyHashIfReady()
    }

    private fun verifyHashIfReady() {
        if (hashVerified || digest == null || expectedSha256 == null) return
        hashVerified = true
        val actual = digest.digest()
        if (!actual.contentEquals(expectedSha256)) {
            throw PayloadHashMismatchException(
                "Operation blob SHA-256 mismatch: expected=${expectedSha256.toHexString()}, actual=${actual.toHexString()}",
            )
        }
    }
}

private class PartitionWriteTracker(
    private val handle: PartitionOutputHandle,
    private val partitionName: String,
    private val expectedSize: Long,
    private val totalOps: Int,
    private val onProgress: ((PartitionProgress) -> Unit)?,
) {
    val buffer = ByteArray(STREAM_BUFFER_SIZE)
    val zeroBuffer = ByteArray(STREAM_BUFFER_SIZE)
    private val digest = MessageDigest.getInstance("SHA-256")
    var expectedNextOffset = 0L
        private set
    private var isStrictlySequential = true
    private var bytesWrittenTotal = 0L
    private var lastProgressNotifyMs = 0L

    fun writeChunk(
        offset: Long,
        data: ByteArray,
        length: Int,
    ) {
        handle.writeAt(offset, data, 0, length)
        if (isStrictlySequential) {
            if (offset == expectedNextOffset) {
                digest.update(data, 0, length)
                expectedNextOffset += length
            } else {
                isStrictlySequential = false
            }
        }
        bytesWrittenTotal += length
    }

    fun emitProgress(
        completedOps: Int,
        force: Boolean = false,
    ) {
        val callback = onProgress ?: return
        val now = System.currentTimeMillis()
        if (force || now - lastProgressNotifyMs >= 150L) {
            lastProgressNotifyMs = now
            callback(
                PartitionProgress(
                    partitionName = partitionName,
                    bytesWritten = bytesWrittenTotal,
                    totalBytes = expectedSize,
                    completedOperations = completedOps,
                    totalOperations = totalOps,
                ),
            )
        }
    }

    suspend fun resolveSha256(finalSize: Long): String {
        if (isStrictlySequential && expectedNextOffset == finalSize) {
            return digest.digest().toHexString()
        }
        val fallbackDigest = MessageDigest.getInstance("SHA-256")
        var offset = 0L
        while (offset < finalSize) {
            coroutineContext.ensureActive()
            val want = minOf(buffer.size.toLong(), finalSize - offset).toInt()
            val read = handle.readAt(offset, buffer, want)
            if (read <= 0) {
                throw EOFException("Unexpected EOF hashing extracted partition at offset $offset / $finalSize")
            }
            fallbackDigest.update(buffer, 0, read)
            offset += read
        }
        return fallbackDigest.digest().toHexString()
    }
}

object PartitionExtractor {
    suspend fun extract(
        source: RandomAccessSource,
        dataSectionOffset: Long,
        blockSize: Long,
        partition: PartitionEntry,
        outputFactory: PartitionOutputFactory,
        onProgress: ((PartitionProgress) -> Unit)? = null,
    ): PartitionDumpResult =
        withContext(Dispatchers.IO) {
            val safeName = PartitionNameSanitizer.requireSafePartitionName(partition.name)
            if (blockSize <= 0L) {
                throw PayloadFormatException("Invalid blockSize $blockSize for '$safeName'")
            }
            val update = partition.partitionUpdate
            val expectedSize = if (partition.hasExplicitSize) partition.sizeBytes else null
            val displayExpectedSize = partition.sizeBytes
            validateSupportedOps(safeName, update.operationsList)

            val handle = outputFactory.openPart(safeName, displayExpectedSize)
            try {
                val tracker =
                    PartitionWriteTracker(
                        handle = handle,
                        partitionName = safeName,
                        expectedSize = displayExpectedSize,
                        totalOps = update.operationsCount,
                        onProgress = onProgress,
                    )

                tracker.emitProgress(completedOps = 0, force = true)
                for ((opIndex, op) in update.operationsList.withIndex()) {
                    coroutineContext.ensureActive()
                    when (op.type) {
                        InstallOperation.Type.ZERO,
                        InstallOperation.Type.DISCARD,
                        -> writeZeroExtents(opIndex, op, safeName, blockSize, expectedSize, tracker)

                        InstallOperation.Type.REPLACE,
                        InstallOperation.Type.REPLACE_BZ,
                        InstallOperation.Type.REPLACE_XZ,
                        InstallOperation.Type.REPLACE_ZSTD,
                        -> extractCompressedOperation(opIndex, op, safeName, source, dataSectionOffset, blockSize, expectedSize, tracker)

                        else -> Unit
                    }
                    tracker.emitProgress(completedOps = opIndex + 1)
                }

                coroutineContext.ensureActive()
                val finalSize =
                    if (expectedSize != null) {
                        handle.truncateOrExtend(expectedSize)
                        expectedSize
                    } else {
                        tracker.expectedNextOffset
                    }

                val actualHashHex = tracker.resolveSha256(finalSize)
                val expectedHex = partition.expectedSha256Hex
                val verified =
                    if (expectedHex != null) {
                        if (!actualHashHex.equals(expectedHex, ignoreCase = true)) {
                            throw PayloadHashMismatchException(
                                "Partition '$safeName' SHA-256 mismatch: expected=$expectedHex, actual=$actualHashHex",
                            )
                        }
                        true
                    } else {
                        false
                    }

                val outputLocation = handle.finalize()
                tracker.emitProgress(completedOps = update.operationsCount, force = true)
                PartitionDumpResult(
                    partitionName = safeName,
                    outputLocation = outputLocation,
                    sizeBytes = finalSize,
                    sha256Hex = actualHashHex,
                    verified = verified,
                )
            } catch (t: Throwable) {
                handle.abortAndDelete()
                if (t is CancellationException) throw t
                throw t
            }
        }

    private fun validateSupportedOps(
        safeName: String,
        operations: List<InstallOperation>,
    ) {
        for (op in operations) {
            when (op.type) {
                InstallOperation.Type.REPLACE,
                InstallOperation.Type.REPLACE_BZ,
                InstallOperation.Type.REPLACE_XZ,
                InstallOperation.Type.REPLACE_ZSTD,
                InstallOperation.Type.ZERO,
                InstallOperation.Type.DISCARD,
                -> Unit
                else ->
                    throw UnsupportedOperationException(
                        "Operation type ${op.type} in partition '$safeName' is not supported (delta OTAs require source images)",
                    )
            }
        }
    }

    private suspend fun writeZeroExtents(
        opIndex: Int,
        op: InstallOperation,
        safeName: String,
        blockSize: Long,
        expectedSize: Long?,
        tracker: PartitionWriteTracker,
    ) {
        for (extent in op.dstExtentsList) {
            val (extentStart, extentLength) =
                computeExtentRange(safeName, extent.startBlock, extent.numBlocks, blockSize, expectedSize)
            var written = 0L
            while (written < extentLength) {
                coroutineContext.ensureActive()
                val chunk = minOf(tracker.zeroBuffer.size.toLong(), extentLength - written).toInt()
                tracker.writeChunk(extentStart + written, tracker.zeroBuffer, chunk)
                written += chunk
                tracker.emitProgress(opIndex)
            }
        }
    }

    private suspend fun extractCompressedOperation(
        opIndex: Int,
        op: InstallOperation,
        safeName: String,
        source: RandomAccessSource,
        dataSectionOffset: Long,
        blockSize: Long,
        expectedSize: Long?,
        tracker: PartitionWriteTracker,
    ) {
        if (op.dataOffset < 0L || op.dataLength < 0L) {
            throw PayloadFormatException("Negative operation data offset/length in '$safeName' op $opIndex")
        }
        val blobOffset =
            try {
                Math.addExact(dataSectionOffset, op.dataOffset)
            } catch (e: ArithmeticException) {
                throw PayloadFormatException("Operation $opIndex dataOffset overflows in '$safeName'", e)
            }
        val blobLength = op.dataLength
        if (blobOffset > source.length || blobLength > source.length - blobOffset) {
            throw PayloadFormatException(
                "Operation $opIndex in '$safeName' references out-of-bounds data [$blobOffset, +$blobLength]",
            )
        }
        val expectedBlobHash =
            if (op.hasDataSha256Hash() && !op.dataSha256Hash.isEmpty) {
                op.dataSha256Hash.toByteArray()
            } else {
                null
            }
        val bounded =
            BoundedRandomAccessInputStream(
                source = source,
                startOffset = blobOffset,
                totalLength = blobLength,
                expectedSha256 = expectedBlobHash,
            )
        openOperationInputStream(op.type, bounded).use { stream ->
            for (extent in op.dstExtentsList) {
                val (extentStart, extentLength) =
                    computeExtentRange(safeName, extent.startBlock, extent.numBlocks, blockSize, expectedSize)
                var written = 0L
                while (written < extentLength) {
                    coroutineContext.ensureActive()
                    val want = minOf(tracker.buffer.size.toLong(), extentLength - written).toInt()
                    val read = stream.read(tracker.buffer, 0, want)
                    if (read < 0) {
                        throw EOFException(
                            "Operation $opIndex in '$safeName' ended early ($written / $extentLength bytes)",
                        )
                    } else if (read > 0) {
                        tracker.writeChunk(extentStart + written, tracker.buffer, read)
                        written += read
                    }
                    tracker.emitProgress(opIndex)
                }
            }
            bounded.drainAndVerifyHash()
        }
    }

    private fun openOperationInputStream(
        type: InstallOperation.Type,
        bounded: InputStream,
    ): InputStream =
        when (type) {
            InstallOperation.Type.REPLACE -> bounded
            InstallOperation.Type.REPLACE_BZ -> BZip2CompressorInputStream(bounded, true)
            InstallOperation.Type.REPLACE_XZ -> XZInputStream(bounded)
            InstallOperation.Type.REPLACE_ZSTD -> ZstdInputStream(bounded)
            else -> error("Unsupported stream op: $type")
        }

    private fun computeExtentRange(
        safeName: String,
        startBlock: Long,
        numBlocks: Long,
        blockSize: Long,
        expectedPartitionSize: Long?,
    ): Pair<Long, Long> {
        if (startBlock < 0L || numBlocks < 0L) {
            throw PayloadFormatException("Negative extent block values in '$safeName'")
        }
        val extentStart =
            try {
                Math.multiplyExact(startBlock, blockSize)
            } catch (e: ArithmeticException) {
                throw PayloadFormatException("Extent start offset overflows in '$safeName'", e)
            }
        val rawExtentBytes =
            try {
                Math.multiplyExact(numBlocks, blockSize)
            } catch (e: ArithmeticException) {
                throw PayloadFormatException("Extent byte length overflows in '$safeName'", e)
            }
        val clampedLength =
            when {
                rawExtentBytes == 0L -> 0L
                expectedPartitionSize == null -> rawExtentBytes
                extentStart >= expectedPartitionSize -> 0L
                else -> minOf(rawExtentBytes, expectedPartitionSize - extentStart)
            }
        return extentStart to clampedLength
    }
}
