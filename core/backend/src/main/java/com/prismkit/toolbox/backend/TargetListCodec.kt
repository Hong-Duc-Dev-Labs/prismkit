package com.prismkit.toolbox.backend

import com.prismkit.toolbox.model.TargetEntry
import com.prismkit.toolbox.model.TargetMode

/**
 * Parses and formats TrickyStore `target.txt` files while preserving user comments,
 * blank lines, inline comments, and existing line ordering when updating entries.
 */
object TargetListCodec {
    private val PACKAGE_NAME_REGEX = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")

    fun isValidPackageName(packageName: String): Boolean =
        packageName.length <= 255 && PACKAGE_NAME_REGEX.matches(packageName)

    fun parse(rawText: String): List<TargetEntry> {
        if (rawText.isBlank()) return emptyList()
        val ordered = linkedMapOf<String, TargetMode>()
        for (line in rawText.lineSequence()) {
            val entry = parseLineToken(line) ?: continue
            ordered[entry.packageName] = entry.mode
        }
        return ordered.map { (pkg, mode) -> TargetEntry(pkg, mode) }
    }

    fun parseStrict(rawText: String): Result<List<TargetEntry>> =
        runCatching {
            val ordered = linkedMapOf<String, TargetMode>()
            for ((index, rawLine) in rawText.lineSequence().withIndex()) {
                val codePart = rawLine.substringBefore('#').trim()
                if (codePart.isEmpty()) continue
                val entry =
                    parseLineToken(rawLine)
                        ?: throw IllegalArgumentException("Malformed target.txt entry on line ${index + 1}")
                ordered[entry.packageName] = entry.mode
            }
            ordered.map { (pkg, mode) -> TargetEntry(pkg, mode) }
        }

    fun format(
        entries: List<TargetEntry>,
        existingRaw: String? = null,
    ): String {
        val desired = linkedMapOf<String, TargetMode>()
        for (entry in entries) {
            val trimmed = entry.packageName.trim()
            require(isValidPackageName(trimmed)) {
                "Invalid Android package name: ${entry.packageName}"
            }
            desired[trimmed] = entry.mode
        }

        if (existingRaw == null) {
            if (desired.isEmpty()) return ""
            return desired.entries.joinToString(separator = "\n", postfix = "\n") { (pkg, mode) ->
                formatEntry(pkg, mode)
            }
        }

        val normalizedExisting = existingRaw.replace("\r\n", "\n")
        val existingLines =
            if (normalizedExisting.isEmpty()) {
                emptyList()
            } else {
                val stripped = if (normalizedExisting.endsWith("\n")) normalizedExisting.dropLast(1) else normalizedExisting
                stripped.split("\n")
            }

        val emitted = mutableSetOf<String>()
        val outputLines = mutableListOf<String>()

        for (rawLine in existingLines) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                outputLines += rawLine
                continue
            }

            val parsed = parseLineToken(rawLine)
            if (parsed == null) {
                outputLines += rawLine
                continue
            }

            val updatedMode = desired[parsed.packageName]
            if (updatedMode != null && emitted.add(parsed.packageName)) {
                outputLines += rewriteLineWithMode(rawLine, parsed.packageName, updatedMode)
            }
            // Removed or duplicate entries are omitted.
        }

        for ((pkg, mode) in desired) {
            if (pkg !in emitted) {
                outputLines += formatEntry(pkg, mode)
            }
        }

        return if (outputLines.isEmpty()) {
            ""
        } else {
            outputLines.joinToString(separator = "\n", postfix = "\n")
        }
    }

    fun formatEntry(entry: TargetEntry): String {
        val trimmed = entry.packageName.trim()
        require(isValidPackageName(trimmed)) {
            "Invalid Android package name: ${entry.packageName}"
        }
        return formatEntry(trimmed, entry.mode)
    }

    private fun formatEntry(
        packageName: String,
        mode: TargetMode,
    ): String =
        when (mode) {
            TargetMode.AUTO -> packageName
            TargetMode.LEAF -> "$packageName?"
            TargetMode.GENERATE -> "$packageName!"
        }

    private fun parseLineToken(rawLine: String): TargetEntry? {
        val hashIndex = rawLine.indexOf('#')
        val codePart = (if (hashIndex >= 0) rawLine.substring(0, hashIndex) else rawLine).trim()
        if (codePart.isEmpty()) return null

        val mode: TargetMode
        val packageName: String
        when {
            codePart.endsWith("?") -> {
                mode = TargetMode.LEAF
                packageName = codePart.dropLast(1)
            }

            codePart.endsWith("!") -> {
                mode = TargetMode.GENERATE
                packageName = codePart.dropLast(1)
            }

            else -> {
                mode = TargetMode.AUTO
                packageName = codePart
            }
        }

        if (!isValidPackageName(packageName)) return null
        return TargetEntry(packageName = packageName, mode = mode)
    }

    private fun rewriteLineWithMode(
        rawLine: String,
        packageName: String,
        mode: TargetMode,
    ): String {
        val hashIndex = rawLine.indexOf('#')
        val codePart = if (hashIndex >= 0) rawLine.substring(0, hashIndex) else rawLine
        val commentPart = if (hashIndex >= 0) rawLine.substring(hashIndex) else ""

        val leadingWs = codePart.takeWhile { it.isWhitespace() }
        val trailingCodeWs = codePart.takeLastWhile { it.isWhitespace() }
        val formattedToken = formatEntry(packageName, mode)

        return if (commentPart.isEmpty()) {
            leadingWs + formattedToken
        } else {
            leadingWs + formattedToken + trailingCodeWs.ifEmpty { " " } + commentPart
        }
    }
}
