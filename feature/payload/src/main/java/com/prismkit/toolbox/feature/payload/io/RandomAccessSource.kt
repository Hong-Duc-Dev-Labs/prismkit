package com.prismkit.toolbox.feature.payload.io

import android.os.ParcelFileDescriptor
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

interface RandomAccessSource : Closeable {
    val length: Long

    fun readAt(
        offset: Long,
        buffer: ByteArray,
        bufferOffset: Int = 0,
        length: Int = buffer.size - bufferOffset,
    ): Int
}

internal fun validateReadArgs(
    offset: Long,
    buffer: ByteArray,
    bufferOffset: Int,
    length: Int,
) {
    require(offset >= 0L) { "offset must be non-negative: $offset" }
    require(bufferOffset >= 0 && length >= 0 && bufferOffset + length <= buffer.size) {
        "Invalid buffer range: offset=$bufferOffset, length=$length, size=${buffer.size}"
    }
}

fun RandomAccessSource.readFullyAt(
    offset: Long,
    buffer: ByteArray,
    bufferOffset: Int = 0,
    length: Int = buffer.size - bufferOffset,
) {
    validateReadArgs(offset, buffer, bufferOffset, length)
    var remaining = length
    var currentOffset = offset
    var currentBufferOffset = bufferOffset
    while (remaining > 0) {
        val read = readAt(currentOffset, buffer, currentBufferOffset, remaining)
        if (read <= 0) {
            throw EOFException("Unexpected EOF at offset $currentOffset (remaining=$remaining)")
        }
        currentOffset += read
        currentBufferOffset += read
        remaining -= read
    }
}

fun RandomAccessSource.readBytesAt(
    offset: Long,
    length: Int,
): ByteArray {
    require(length >= 0) { "length must be non-negative: $length" }
    val out = ByteArray(length)
    if (length > 0) {
        readFullyAt(offset, out, 0, length)
    }
    return out
}

open class PayloadSourceException(
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

class RangeNotSupportedException(
    message: String,
) : PayloadSourceException(message)

class HttpRangeException(
    val statusCode: Int,
    message: String,
) : PayloadSourceException(message)

class LocalFileRandomAccessSource private constructor(
    private val channel: FileChannel,
    private val backingCloseable: Closeable?,
    override val length: Long,
) : RandomAccessSource {
    override fun readAt(
        offset: Long,
        buffer: ByteArray,
        bufferOffset: Int,
        length: Int,
    ): Int {
        validateReadArgs(offset, buffer, bufferOffset, length)
        if (length == 0) return 0
        if (offset >= this.length) return -1

        val maxReadable = minOf(length.toLong(), this.length - offset).toInt()
        val byteBuffer = ByteBuffer.wrap(buffer, bufferOffset, maxReadable)
        var pos = offset
        var totalRead = 0
        while (byteBuffer.hasRemaining()) {
            val n = channel.read(byteBuffer, pos)
            if (n < 0) break
            if (n == 0) continue
            pos += n
            totalRead += n
        }
        return if (totalRead == 0) -1 else totalRead
    }

    override fun close() {
        var firstError: Throwable? = null
        runCatching { channel.close() }.onFailure { firstError = it }
        backingCloseable?.let { closeable ->
            if (closeable !== channel) {
                runCatching { closeable.close() }.onFailure { err ->
                    if (firstError == null) firstError = err
                }
            }
        }
        firstError?.let { throw it }
    }

    companion object {
        fun fromFile(file: File): LocalFileRandomAccessSource {
            if (!file.exists() || !file.isFile) {
                throw PayloadSourceException("Payload file does not exist: ${file.name}")
            }
            val raf = RandomAccessFile(file, "r")
            return fromChannel(raf.channel, raf)
        }

        fun fromParcelFileDescriptor(pfd: ParcelFileDescriptor): LocalFileRandomAccessSource {
            val fis = ParcelFileDescriptor.AutoCloseInputStream(pfd)
            return try {
                fromChannel(fis.channel, fis)
            } catch (t: Throwable) {
                runCatching { fis.close() }
                throw t
            }
        }

        fun fromChannel(
            channel: FileChannel,
            closeable: Closeable? = null,
        ): LocalFileRandomAccessSource {
            val size =
                try {
                    channel.size()
                } catch (e: IOException) {
                    throw PayloadSourceException("Selected document is not seekable", e)
                }
            if (size < 0L) {
                throw PayloadSourceException("Invalid file length: $size")
            }
            return LocalFileRandomAccessSource(
                channel = channel,
                backingCloseable = closeable,
                length = size,
            )
        }
    }
}

class HttpRangeRandomAccessSource private constructor(
    private val url: String,
    private val client: OkHttpClient,
    private val userAgent: String,
    override val length: Long,
    private val windowSizeBytes: Int,
    initialRequestCount: Int,
) : RandomAccessSource {
    private val lock = Any()
    private var windowStart: Long = 0L
    private var windowEnd: Long = 0L
    private var windowBuffer: ByteArray = ByteArray(0)

    @Volatile
    private var closed: Boolean = false

    @Volatile
    private var activeCall: Call? = null

    private val requestCounter = AtomicInteger(initialRequestCount)

    val requestCount: Int
        get() = requestCounter.get()

    override fun readAt(
        offset: Long,
        buffer: ByteArray,
        bufferOffset: Int,
        length: Int,
    ): Int {
        validateReadArgs(offset, buffer, bufferOffset, length)
        if (closed) throw IOException("HttpRangeRandomAccessSource is closed")
        if (length == 0) return 0
        if (offset >= this.length) return -1

        val maxReadable = minOf(length.toLong(), this.length - offset).toInt()
        synchronized(lock) {
            if (closed) throw IOException("HttpRangeRandomAccessSource is closed")
            if (offset !in windowStart until windowEnd) {
                fetchWindow(offset, forceExactOffset = false)
                if (offset !in windowStart until windowEnd) {
                    fetchWindow(offset, forceExactOffset = true)
                }
            }
            val cachedOffset = (offset - windowStart).toInt()
            val available = (windowEnd - offset).toInt()
            if (cachedOffset < 0 || available <= 0) {
                throw EOFException("No bytes cached after fetching offset $offset")
            }
            val toCopy = minOf(maxReadable, available)
            System.arraycopy(windowBuffer, cachedOffset, buffer, bufferOffset, toCopy)
            return toCopy
        }
    }

    private fun fetchWindow(
        offset: Long,
        forceExactOffset: Boolean,
    ) {
        val window = windowSizeBytes.toLong().coerceAtLeast(4096L)
        val tailStart = maxOf(0L, length - window)
        val fetchStart =
            if (!forceExactOffset && offset >= tailStart) {
                tailStart
            } else {
                offset
            }
        val maxSpanEnd =
            if (fetchStart <= Long.MAX_VALUE - window + 1L) {
                fetchStart + window - 1L
            } else {
                length - 1L
            }
        val fetchEnd = minOf(length - 1L, maxSpanEnd)

        val request =
            Request.Builder()
                .url(url)
                .get()
                .header("User-Agent", userAgent)
                .header("Accept-Encoding", "identity")
                .header("Range", "bytes=$fetchStart-$fetchEnd")
                .build()

        requestCounter.incrementAndGet()
        val call = client.newCall(request)
        activeCall = call
        if (closed) {
            call.cancel()
            activeCall = null
            throw IOException("HttpRangeRandomAccessSource is closed")
        }
        try {
            call.execute().use { response ->
                if (closed) throw IOException("HttpRangeRandomAccessSource is closed")
                when (response.code) {
                    206 -> Unit
                    200 ->
                        throw RangeNotSupportedException(
                            "Server returned HTTP 200 instead of 206 Partial Content; HTTP Range is not supported",
                        )
                    416 ->
                        throw HttpRangeException(
                            416,
                            "Requested byte range $fetchStart-$fetchEnd out of bounds (HTTP 416)",
                        )
                    else -> throw mapHttpError(response.code, "HTTP Range request failed with status ${response.code}")
                }

                val contentRange = response.header("Content-Range")
                val parsedRange =
                    parseContentRange(contentRange)
                        ?: throw PayloadSourceException(
                            "Server returned 206 without valid Content-Range header: $contentRange",
                        )
                if (parsedRange.total != this.length) {
                    throw PayloadSourceException(
                        "Remote file size changed during download (expected=${this.length}, actual=${parsedRange.total})",
                    )
                }
                if (parsedRange.start != fetchStart || parsedRange.end >= this.length) {
                    throw PayloadSourceException(
                        "Unexpected Content-Range ${parsedRange.start}-${parsedRange.end}; expected start $fetchStart",
                    )
                }

                val requestedMax = (fetchEnd - fetchStart + 1L).toInt()
                val serverSpan = parsedRange.end - parsedRange.start + 1L
                val expectedBodyBytes = minOf(requestedMax.toLong(), serverSpan).toInt()

                val bodySource =
                    response.body?.source()
                        ?: throw PayloadSourceException("Empty HTTP 206 response body")
                val bytes = ByteArray(expectedBodyBytes)
                var totalRead = 0
                while (totalRead < expectedBodyBytes) {
                    if (closed) throw IOException("HttpRangeRandomAccessSource is closed")
                    val n = bodySource.read(bytes, totalRead, expectedBodyBytes - totalRead)
                    if (n < 0) break
                    totalRead += n
                }
                if (totalRead != expectedBodyBytes) {
                    throw EOFException(
                        "Truncated HTTP 206 response for range $fetchStart-$fetchEnd ($totalRead / $expectedBodyBytes bytes)",
                    )
                }
                windowStart = fetchStart
                windowEnd = fetchStart + bytes.size
                windowBuffer = bytes
            }
        } finally {
            activeCall = null
        }
    }

    override fun close() {
        closed = true
        activeCall?.cancel()
    }

    private data class ContentRangeSpec(
        val start: Long,
        val end: Long,
        val total: Long,
    )

    companion object {
        const val DEFAULT_USER_AGENT = "Dalvik/2.1.0 (Linux; U; Android 15; PrismKit)"
        const val DEFAULT_WINDOW_SIZE_BYTES = 1024 * 1024

        private val CONTENT_RANGE_REGEX =
            Regex("""^bytes\s+(\d+)-(\d+)/(\d+)$""", RegexOption.IGNORE_CASE)

        private val sharedDefaultClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build()
        }

        fun defaultOkHttpClient(): OkHttpClient = sharedDefaultClient

        fun open(
            url: String,
            client: OkHttpClient = defaultOkHttpClient(),
            userAgent: String = DEFAULT_USER_AGENT,
            windowSizeBytes: Int = DEFAULT_WINDOW_SIZE_BYTES,
            onActiveCallChange: ((Call?) -> Unit)? = null,
        ): HttpRangeRandomAccessSource {
            val httpUrl = validateHttpUrl(url)
            val effectiveUa = userAgent.trim().ifEmpty { DEFAULT_USER_AGENT }
            var requestsMade = 1
            val lengthFromHead = probeWithHead(client, httpUrl, effectiveUa, onActiveCallChange)
            val totalLength =
                if (lengthFromHead != null) {
                    lengthFromHead
                } else {
                    requestsMade++
                    probeWithRangeZero(client, httpUrl, effectiveUa, onActiveCallChange)
                }

            return HttpRangeRandomAccessSource(
                url = httpUrl.toString(),
                client = client,
                userAgent = effectiveUa,
                length = totalLength,
                windowSizeBytes = windowSizeBytes,
                initialRequestCount = requestsMade,
            )
        }

        private fun validateHttpUrl(rawUrl: String): HttpUrl {
            val httpUrl =
                rawUrl.trim().toHttpUrlOrNull()
                    ?: throw PayloadSourceException("Invalid HTTP/HTTPS URL")
            if (httpUrl.scheme != "http" && httpUrl.scheme != "https") {
                throw PayloadSourceException("Only http:// and https:// URLs are supported")
            }
            return httpUrl
        }

        private fun baseRequestBuilder(
            httpUrl: HttpUrl,
            userAgent: String,
        ): Request.Builder =
            Request.Builder()
                .url(httpUrl)
                .header("User-Agent", userAgent)
                .header("Accept-Encoding", "identity")

        private fun probeWithHead(
            client: OkHttpClient,
            httpUrl: HttpUrl,
            userAgent: String,
            onActiveCallChange: ((Call?) -> Unit)?,
        ): Long? {
            val call = client.newCall(baseRequestBuilder(httpUrl, userAgent).head().build())
            onActiveCallChange?.invoke(call)
            return try {
                call.execute().use { resp ->
                    if (resp.isSuccessful) {
                        val acceptRanges = resp.header("Accept-Ranges")
                        if (acceptRanges != null && acceptRanges.equals("none", ignoreCase = true)) {
                            throw RangeNotSupportedException("Server does not support byte ranges (Accept-Ranges: none)")
                        }
                        val supportsBytes =
                            acceptRanges
                                ?.split(',')
                                ?.any { it.trim().equals("bytes", ignoreCase = true) } == true
                        val contentLength = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                        return if (supportsBytes && contentLength > 0L) contentLength else null
                    }
                    if (resp.code == 405 || resp.code == 501) return null
                    throw mapHttpError(resp.code, "HEAD probe failed with HTTP ${resp.code}")
                }
            } finally {
                onActiveCallChange?.invoke(null)
            }
        }

        private fun probeWithRangeZero(
            client: OkHttpClient,
            httpUrl: HttpUrl,
            userAgent: String,
            onActiveCallChange: ((Call?) -> Unit)?,
        ): Long {
            val call =
                client.newCall(
                    baseRequestBuilder(httpUrl, userAgent)
                        .get()
                        .header("Range", "bytes=0-0")
                        .build(),
                )
            onActiveCallChange?.invoke(call)
            return try {
                call.execute().use { resp ->
                    when (resp.code) {
                        206 -> {
                            val parsed =
                                parseContentRange(resp.header("Content-Range"))
                                    ?: throw RangeNotSupportedException(
                                        "Server returned HTTP 206 without a valid total length in Content-Range",
                                    )
                            if (parsed.total <= 0L) {
                                throw PayloadSourceException("Remote file is empty (0 bytes)")
                            }
                            parsed.total
                        }
                        200 ->
                            throw RangeNotSupportedException(
                                "Server does not support HTTP Range requests (returned HTTP 200)",
                            )
                        416 ->
                            throw HttpRangeException(
                                416,
                                "Remote file rejected range bytes=0-0 (HTTP 416)",
                            )
                        else -> throw mapHttpError(resp.code, "Range probe failed with HTTP ${resp.code}")
                    }
                }
            } finally {
                onActiveCallChange?.invoke(null)
            }
        }

        private fun mapHttpError(
            statusCode: Int,
            fallbackMessage: String,
        ): HttpRangeException =
            when (statusCode) {
                401, 403 ->
                    HttpRangeException(
                        statusCode,
                        "Access denied or expired signed URL (HTTP $statusCode)",
                    )
                404, 410 ->
                    HttpRangeException(
                        statusCode,
                        "Remote OTA file not found (HTTP $statusCode)",
                    )
                else -> HttpRangeException(statusCode, fallbackMessage)
            }

        private fun parseContentRange(header: String?): ContentRangeSpec? {
            if (header.isNullOrBlank()) return null
            val match = CONTENT_RANGE_REGEX.matchEntire(header.trim()) ?: return null
            val start = match.groupValues[1].toLongOrNull() ?: return null
            val end = match.groupValues[2].toLongOrNull() ?: return null
            val total = match.groupValues[3].toLongOrNull() ?: return null
            if (end < start || total <= end) return null
            return ContentRangeSpec(start = start, end = end, total = total)
        }
    }
}
