package com.prismkit.toolbox.backend

import com.prismkit.toolbox.model.SecurityPatchConfig
import com.prismkit.toolbox.model.SecurityPatchSource
import java.time.Clock
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale

/**
 * Validates and codecs TrickyStore `security_patch.txt` configuration values.
 * Enforces strict calendar verification (`uuuuMMdd` / `uuuu-MM-dd` with `ResolverStyle.STRICT`)
 * and supports TrickyStore tokens (`prop`, `no`, `yyyyMM`, `yyyy-MM`).
 */
object SecurityPatchValidator {
    private const val MIN_YEAR = 1970
    private const val MAX_YEAR = 2100

    private val COMPACT_DATE_FORMATTER =
        DateTimeFormatter.ofPattern("uuuuMMdd", Locale.ROOT).withResolverStyle(ResolverStyle.STRICT)
    private val DASHED_DATE_FORMATTER =
        DateTimeFormatter.ofPattern("uuuu-MM-dd", Locale.ROOT).withResolverStyle(ResolverStyle.STRICT)

    private val EIGHT_DIGITS_REGEX = Regex("^\\d{8}$")
    private val DASHED_DATE_REGEX = Regex("^\\d{4}-\\d{2}-\\d{2}$")
    private val SIX_DIGITS_REGEX = Regex("^\\d{6}$")
    private val DASHED_MONTH_REGEX = Regex("^\\d{4}-\\d{2}$")

    fun isValidYyyyMmDd(value: String): Boolean {
        val trimmed = value.trim()
        if (!EIGHT_DIGITS_REGEX.matches(trimmed)) return false
        return parseStrictLocalDate(trimmed, COMPACT_DATE_FORMATTER) != null
    }

    fun isValidTrickyStoreToken(value: String): Boolean {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) return true
        return normalizeToken(trimmed, allowSpecialTokens = true).isSuccess
    }

    fun normalizeFromPif(pifSecurityPatch: String): Result<String> {
        val trimmed = pifSecurityPatch.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("PIF profile has no SECURITY_PATCH date"))
        }
        val parsed =
            parseStrictLocalDate(trimmed, DASHED_DATE_FORMATTER)
                ?: parseStrictLocalDate(trimmed, COMPACT_DATE_FORMATTER)
                ?: return Result.failure(
                    IllegalArgumentException("Unsupported PIF SECURITY_PATCH date: $trimmed"),
                )
        return Result.success(parsed.format(COMPACT_DATE_FORMATTER))
    }

    fun todayYyyyMmDd(clock: Clock = Clock.systemDefaultZone()): String =
        LocalDate.now(clock).format(COMPACT_DATE_FORMATTER)

    fun validateConfig(
        config: SecurityPatchConfig,
        allowSpecialTokens: Boolean = true,
    ): Result<SecurityPatchConfig> {
        val all = normalizeToken(config.all, allowSpecialTokens).getOrElse { return Result.failure(it) }
        val system = normalizeToken(config.system, allowSpecialTokens).getOrElse { return Result.failure(it) }
        val boot = normalizeToken(config.boot, allowSpecialTokens).getOrElse { return Result.failure(it) }
        val vendor = normalizeToken(config.vendor, allowSpecialTokens).getOrElse { return Result.failure(it) }

        return Result.success(
            config.copy(
                all = all,
                system = system,
                boot = boot,
                vendor = vendor,
            ),
        )
    }

    fun parse(rawText: String): Result<SecurityPatchConfig> {
        var all = ""
        var system = ""
        var boot = ""
        var vendor = ""
        var sawKeyValue = false
        var sawBareToken = false

        for (rawLine in rawText.lineSequence()) {
            val cleaned = rawLine.substringBefore('#').trim()
            if (cleaned.isEmpty()) continue

            val eqIndex = cleaned.indexOf('=')
            if (eqIndex < 0) {
                if (sawKeyValue || sawBareToken) {
                    return Result.failure(
                        IllegalArgumentException("Invalid security_patch.txt line without '=': $cleaned"),
                    )
                }
                all = normalizeToken(cleaned, allowSpecialTokens = true).getOrElse { return Result.failure(it) }
                sawBareToken = true
                continue
            }

            if (sawBareToken) {
                return Result.failure(
                    IllegalArgumentException("Cannot mix bare security patch date with key=value entries"),
                )
            }
            sawKeyValue = true

            val key = cleaned.substring(0, eqIndex).trim().lowercase(Locale.ROOT)
            val value = cleaned.substring(eqIndex + 1).trim()
            val normalizedValue =
                normalizeToken(value, allowSpecialTokens = true).getOrElse { return Result.failure(it) }

            when (key) {
                "all" -> all = normalizedValue
                "system" -> system = normalizedValue
                "boot" -> boot = normalizedValue
                "vendor" -> vendor = normalizedValue
                else ->
                    return Result.failure(
                        IllegalArgumentException("Unsupported security_patch.txt key: $key"),
                    )
            }
        }

        return Result.success(
            SecurityPatchConfig(
                all = all,
                system = system,
                boot = boot,
                vendor = vendor,
                source = SecurityPatchSource.MANUAL,
            ),
        )
    }

    fun format(config: SecurityPatchConfig): Result<String> {
        val validated = validateConfig(config, allowSpecialTokens = true).getOrElse { return Result.failure(it) }
        if (validated.isEmpty) return Result.success("")

        val lines = buildList {
            if (validated.all.isNotEmpty()) add("all=${validated.all}")
            if (validated.system.isNotEmpty()) add("system=${validated.system}")
            if (validated.boot.isNotEmpty()) add("boot=${validated.boot}")
            if (validated.vendor.isNotEmpty()) add("vendor=${validated.vendor}")
        }
        return Result.success(lines.joinToString(separator = "\n", postfix = "\n"))
    }

    private fun normalizeToken(
        raw: String,
        allowSpecialTokens: Boolean,
    ): Result<String> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return Result.success("")

        if (allowSpecialTokens) {
            if (trimmed.equals("prop", ignoreCase = true)) return Result.success("prop")
            if (trimmed.equals("no", ignoreCase = true)) return Result.success("no")
        }

        if (EIGHT_DIGITS_REGEX.matches(trimmed)) {
            val date = parseStrictLocalDate(trimmed, COMPACT_DATE_FORMATTER)
                ?: return Result.failure(IllegalArgumentException("Invalid calendar date: $trimmed"))
            return Result.success(date.format(COMPACT_DATE_FORMATTER))
        }

        if (DASHED_DATE_REGEX.matches(trimmed)) {
            val date = parseStrictLocalDate(trimmed, DASHED_DATE_FORMATTER)
                ?: return Result.failure(IllegalArgumentException("Invalid calendar date: $trimmed"))
            return Result.success(date.format(COMPACT_DATE_FORMATTER))
        }

        if (allowSpecialTokens && SIX_DIGITS_REGEX.matches(trimmed)) {
            val year = trimmed.substring(0, 4).toInt()
            val month = trimmed.substring(4, 6).toInt()
            if (year in MIN_YEAR..MAX_YEAR && month in 1..12) {
                return Result.success(trimmed)
            }
        }

        if (allowSpecialTokens && DASHED_MONTH_REGEX.matches(trimmed)) {
            val year = trimmed.substring(0, 4).toInt()
            val month = trimmed.substring(5, 7).toInt()
            if (year in MIN_YEAR..MAX_YEAR && month in 1..12) {
                return Result.success(trimmed.replace("-", ""))
            }
        }

        return Result.failure(
            IllegalArgumentException("Invalid security patch value '$trimmed'; expected yyyyMMdd"),
        )
    }

    private fun parseStrictLocalDate(
        value: String,
        formatter: DateTimeFormatter,
    ): LocalDate? =
        runCatching {
            val date = LocalDate.parse(value, formatter)
            if (date.year in MIN_YEAR..MAX_YEAR) date else null
        }.getOrNull()
}
