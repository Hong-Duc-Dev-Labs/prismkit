package com.prismkit.toolbox.privilege

import com.prismkit.toolbox.model.PrivilegeMode
import com.prismkit.toolbox.model.PrivilegeStatus
import com.prismkit.toolbox.model.ShellResult
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

interface PrivilegeProvider {
    val mode: PrivilegeMode

    suspend fun detectStatus(): PrivilegeStatus

    suspend fun exec(vararg argv: String): ShellResult

    suspend fun readFile(path: String): Result<ByteArray>

    suspend fun writeFileAtomic(
        path: String,
        bytes: ByteArray,
        modeOctal: String = "0644",
    ): Result<Unit>

    suspend fun grantAppPermission(permission: String): Result<Unit>
}

object PrivilegePathValidator {
    val ALLOWED_WRITE_PREFIXES: List<String> =
        listOf(
            "/data/adb/",
            "/data/local/tmp/",
            "/data/data/com.prismkit.toolbox/",
            "/data/user/0/com.prismkit.toolbox/",
        )

    val ALLOWED_READ_PREFIXES: List<String> =
        ALLOWED_WRITE_PREFIXES +
            listOf(
                "/sys/",
                "/proc/",
                "/system/",
                "/vendor/",
                "/product/",
                "/odm/",
            )

    private val SAFE_PATH_REGEX = Regex("^/[A-Za-z0-9._/@:+-]+$")
    private val OCTAL_MODE_REGEX = Regex("^[0-7]{3,4}$")
    private val PERMISSION_REGEX = Regex("^[A-Za-z0-9._]+$")

    fun validateReadPath(path: String): Result<String> = validatePath(path, ALLOWED_READ_PREFIXES)

    fun validateWritePath(path: String): Result<String> = validatePath(path, ALLOWED_WRITE_PREFIXES)

    fun isCanonicalPathAllowed(
        canonicalPath: String,
        allowedPrefixes: List<String>,
    ): Boolean =
        allowedPrefixes.any { prefix ->
            val trimmed = prefix.trimEnd('/')
            canonicalPath == trimmed || canonicalPath.startsWith(prefix)
        }

    fun validateOctalMode(modeOctal: String): Result<String> {
        if (!OCTAL_MODE_REGEX.matches(modeOctal)) {
            return Result.failure(IllegalArgumentException("Invalid octal permission mode: $modeOctal"))
        }
        return Result.success(modeOctal)
    }

    fun validatePermission(permission: String): Result<String> {
        if (permission.isBlank() || !PERMISSION_REGEX.matches(permission)) {
            return Result.failure(IllegalArgumentException("Invalid Android permission name: $permission"))
        }
        return Result.success(permission)
    }

    fun posixShellQuote(arg: String): String {
        require('\u0000' !in arg) { "Shell argument cannot contain NUL byte" }
        return "'" + arg.replace("'", "'\\''") + "'"
    }

    private fun validatePath(
        path: String,
        allowedPrefixes: List<String>,
    ): Result<String> {
        if (path.isBlank()) {
            return Result.failure(IllegalArgumentException("Path cannot be blank"))
        }
        if ('\u0000' in path || '\n' in path || '\r' in path) {
            return Result.failure(IllegalArgumentException("Path contains illegal control characters"))
        }
        if (!path.startsWith("/") || path.endsWith("/") || "//" in path) {
            return Result.failure(IllegalArgumentException("Path must be a normalized absolute file path"))
        }
        if (!SAFE_PATH_REGEX.matches(path)) {
            return Result.failure(IllegalArgumentException("Path contains disallowed characters: $path"))
        }
        val segments = path.split('/')
        if (segments.any { it == ".." || it == "." }) {
            return Result.failure(IllegalArgumentException("Path traversal segments are not allowed: $path"))
        }
        if (allowedPrefixes.none { prefix -> path.startsWith(prefix) && path.length > prefix.length }) {
            return Result.failure(IllegalArgumentException("Path is outside allowed privilege prefixes: $path"))
        }
        return Result.success(path)
    }
}

internal fun buildPermissionGrantArgv(
    packageName: String,
    permission: String,
): Result<List<String>> {
    val validPerm = PrivilegePathValidator.validatePermission(permission).getOrElse { return Result.failure(it) }
    val argv =
        when (validPerm) {
            "android.permission.WRITE_SETTINGS" ->
                listOf("appops", "set", packageName, "WRITE_SETTINGS", "allow")
            "android.permission.SYSTEM_ALERT_WINDOW" ->
                listOf("appops", "set", packageName, "SYSTEM_ALERT_WINDOW", "allow")
            else -> listOf("pm", "grant", packageName, validPerm)
        }
    return Result.success(argv)
}

internal fun readBoundedBytes(
    stream: InputStream,
    maxBytes: Int,
): ByteArray {
    val buffer = ByteArray(8192)
    val out = ByteArrayOutputStream()
    var total = 0
    while (true) {
        val read = stream.read(buffer)
        if (read <= 0) break
        total += read
        if (total > maxBytes) {
            throw IllegalStateException("File exceeds maximum allowed size ($maxBytes bytes)")
        }
        out.write(buffer, 0, read)
    }
    return out.toByteArray()
}

internal class BoundedLineList(
    private val maxBytes: Int,
) : AbstractMutableList<String>() {
    private val delegate = ArrayList<String>()
    private var usedBytes = 0

    override val size: Int
        get() = delegate.size

    override fun get(index: Int): String = delegate[index]

    override fun add(
        index: Int,
        element: String,
    ) {
        val remaining = maxBytes - usedBytes
        if (remaining <= 0) return
        val utf8Bytes = element.toByteArray(Charsets.UTF_8)
        if (utf8Bytes.size + 1 <= remaining) {
            delegate.add(index, element)
            usedBytes += utf8Bytes.size + 1
        } else {
            val truncated = truncateUtf8(element, remaining)
            if (truncated.isNotEmpty()) {
                delegate.add(index, truncated)
            }
            usedBytes = maxBytes
        }
    }

    override fun removeAt(index: Int): String = delegate.removeAt(index)

    override fun set(
        index: Int,
        element: String,
    ): String = delegate.set(index, element)
}

internal fun runBoundedProcess(
    argv: Array<out String>,
    timeoutSeconds: Long = 10L,
    maxOutputBytes: Int = 256 * 1024,
): ShellResult {
    if (argv.isEmpty()) {
        return ShellResult(exitCode = -1, stderr = listOf("Empty command"))
    }
    for (arg in argv) {
        if ('\u0000' in arg) {
            return ShellResult(exitCode = -1, stderr = listOf("Command argument contains NUL byte"))
        }
    }

    return runCatching {
        val process = ProcessBuilder(*argv).start()
        val remainingBudget = AtomicInteger(maxOutputBytes)
        val outLock = Any()
        val errLock = Any()
        val stdout = mutableListOf<String>()
        val stderr = mutableListOf<String>()

        val outThread =
            thread(start = true, name = "prism-proc-stdout") {
                readBoundedLines(process.inputStream, remainingBudget, outLock, stdout)
            }
        val errThread =
            thread(start = true, name = "prism-proc-stderr") {
                readBoundedLines(process.errorStream, remainingBudget, errLock, stderr)
            }

        val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
        if (!finished) {
            process.destroyForcibly()
            outThread.join(500L)
            errThread.join(500L)
            return@runCatching ShellResult(
                exitCode = -1,
                stdout = synchronized(outLock) { stdout.toList() },
                stderr = synchronized(errLock) { stderr.toList() } + "Command timed out after ${timeoutSeconds}s",
            )
        }

        outThread.join(1_000L)
        errThread.join(1_000L)
        ShellResult(
            exitCode = process.exitValue(),
            stdout = synchronized(outLock) { stdout.toList() },
            stderr = synchronized(errLock) { stderr.toList() },
        )
    }.getOrElse { err ->
        ShellResult(
            exitCode = -1,
            stderr = listOf(err.message ?: "Process execution failed"),
        )
    }
}

private fun readBoundedLines(
    stream: InputStream,
    remainingBudget: AtomicInteger,
    lock: Any,
    sink: MutableList<String>,
) {
    runCatching {
        BufferedReader(InputStreamReader(stream)).use { reader ->
            while (true) {
                val line = reader.readLine() ?: break
                val utf8Cost = line.toByteArray(Charsets.UTF_8).size + 1
                val previous = remainingBudget.getAndAdd(-utf8Cost)
                if (previous <= 0) {
                    break
                }
                val toAppend =
                    if (utf8Cost <= previous) {
                        line
                    } else {
                        truncateUtf8(line, previous)
                    }
                if (toAppend.isNotEmpty()) {
                    synchronized(lock) {
                        sink += toAppend
                    }
                }
                if (utf8Cost > previous) break
            }
        }
    }
}

internal fun truncateUtf8(
    text: String,
    maxBytes: Int,
): String {
    if (maxBytes <= 0) return ""
    val bytes = text.toByteArray(Charsets.UTF_8)
    if (bytes.size <= maxBytes) return text
    var end = maxBytes
    // Walk back past any UTF-8 continuation bytes (10xxxxxx) and incomplete multi-byte leader.
    while (end > 0 && (bytes[end].toInt() and 0xC0) == 0x80) {
        end--
    }
    return String(bytes, 0, end, Charsets.UTF_8)
}
