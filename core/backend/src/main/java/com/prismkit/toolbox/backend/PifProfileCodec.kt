package com.prismkit.toolbox.backend

import com.prismkit.toolbox.model.IntegrityBundle
import com.prismkit.toolbox.model.PifProfile
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Parses, validates, and formats PlayIntegrityFix / PlayIntegrityFork JSON profiles (`pif.json`,
 * `custom.pif.json`, and `Pif-props.json`) while preserving unknown extra fields verbatim.
 */
object PifProfileCodec {
    private val CANONICAL_KEYS =
        setOf(
            "DEVICE",
            "FINGERPRINT",
            "MANUFACTURER",
            "MODEL",
            "PRODUCT",
            "SECURITY_PATCH",
            "DEVICE_INITIAL_SDK_INT",
        )

    private val PRETTY_JSON =
        Json {
            prettyPrint = true
            ignoreUnknownKeys = true
            encodeDefaults = false
        }

    fun parseJson(rawJson: String): Result<PifProfile> =
        runCatching {
            val trimmed = rawJson.trim()
            require(trimmed.isNotEmpty()) { "PIF JSON cannot be empty" }
            val element = PRETTY_JSON.parseToJsonElement(trimmed)
            val obj =
                element as? JsonObject
                    ?: throw IllegalArgumentException("PIF JSON must be a JSON object")

            val extraProps = linkedMapOf<String, String>()
            for ((key, value) in obj) {
                if (key in CANONICAL_KEYS) continue
                if (value is JsonNull) continue
                val primitive =
                    value as? JsonPrimitive
                        ?: throw IllegalArgumentException("PIF property '$key' must be a JSON primitive")
                extraProps[key] = primitive.content
            }

            PifProfile(
                device = obj.readPrimitiveString("DEVICE"),
                fingerprint = obj.readPrimitiveString("FINGERPRINT"),
                manufacturer = obj.readPrimitiveString("MANUFACTURER"),
                model = obj.readPrimitiveString("MODEL"),
                product = obj.readPrimitiveString("PRODUCT"),
                securityPatch = obj.readPrimitiveString("SECURITY_PATCH"),
                deviceInitialSdkInt = obj.readPrimitiveString("DEVICE_INITIAL_SDK_INT"),
                extraProps = extraProps,
            )
        }

    fun validate(profile: PifProfile): Result<PifProfile> {
        val normalized =
            profile.copy(
                device = profile.device.trim(),
                fingerprint = profile.fingerprint.trim(),
                manufacturer = profile.manufacturer.trim(),
                model = profile.model.trim(),
                product = profile.product.trim(),
                securityPatch = profile.securityPatch.trim(),
                deviceInitialSdkInt = profile.deviceInitialSdkInt.trim(),
            )
        if (normalized.fingerprint.isBlank()) {
            return Result.failure(IllegalArgumentException("PIF FINGERPRINT cannot be blank"))
        }
        if (normalized.deviceInitialSdkInt.isNotEmpty()) {
            val sdkInt = normalized.deviceInitialSdkInt.toIntOrNull()
            if (sdkInt == null || sdkInt !in 1..99) {
                return Result.failure(
                    IllegalArgumentException(
                        "Invalid DEVICE_INITIAL_SDK_INT: ${normalized.deviceInitialSdkInt}",
                    ),
                )
            }
        }
        if (normalized.securityPatch.isNotEmpty()) {
            SecurityPatchValidator.normalizeFromPif(normalized.securityPatch).getOrElse {
                return Result.failure(
                    IllegalArgumentException(
                        "Invalid PIF SECURITY_PATCH date: ${normalized.securityPatch}",
                    ),
                )
            }
        }
        return Result.success(normalized)
    }

    fun formatJson(profile: PifProfile): String {
        val jsonObj =
            buildJsonObject {
                if (profile.manufacturer.isNotBlank()) put("MANUFACTURER", profile.manufacturer)
                if (profile.model.isNotBlank()) put("MODEL", profile.model)
                if (profile.fingerprint.isNotBlank()) put("FINGERPRINT", profile.fingerprint)
                if (profile.product.isNotBlank()) put("PRODUCT", profile.product)
                if (profile.device.isNotBlank()) put("DEVICE", profile.device)
                if (profile.securityPatch.isNotBlank()) put("SECURITY_PATCH", profile.securityPatch)
                if (profile.deviceInitialSdkInt.isNotBlank()) {
                    put("DEVICE_INITIAL_SDK_INT", profile.deviceInitialSdkInt)
                }
                for ((key, value) in profile.extraProps) {
                    if (key !in CANONICAL_KEYS && key.isNotBlank()) {
                        put(key, value)
                    }
                }
            }
        return PRETTY_JSON.encodeToString(JsonObject.serializer(), jsonObj) + "\n"
    }

    private fun JsonObject.readPrimitiveString(key: String): String {
        val raw = this[key] ?: return ""
        if (raw is JsonNull) return ""
        val primitive =
            raw as? JsonPrimitive
                ?: throw IllegalArgumentException("PIF property '$key' must be a JSON primitive")
        return primitive.content
    }
}

/**
 * Versioned export/import codec for [IntegrityBundle] backups.
 */
object IntegrityBundleCodec {
    const val MAX_BUNDLE_BYTES = 2 * 1024 * 1024

    private val BUNDLE_JSON =
        Json {
            prettyPrint = true
            encodeDefaults = true
            ignoreUnknownKeys = true
        }

    fun encode(
        bundle: IntegrityBundle,
        includeKeybox: Boolean = true,
    ): String {
        val sanitized =
            bundle.copy(
                schemaVersion = IntegrityBundle.CURRENT_SCHEMA_VERSION,
                keyboxXml = if (includeKeybox) bundle.keyboxXml else null,
            )
        return BUNDLE_JSON.encodeToString(IntegrityBundle.serializer(), sanitized) + "\n"
    }

    fun decodeAndValidate(rawJson: String): Result<IntegrityBundle> {
        if (rawJson.isBlank()) {
            return Result.failure(IllegalArgumentException("Integrity bundle JSON is empty"))
        }
        if (rawJson.toByteArray(Charsets.UTF_8).size > MAX_BUNDLE_BYTES) {
            return Result.failure(
                IllegalArgumentException("Integrity bundle exceeds maximum size ($MAX_BUNDLE_BYTES bytes)"),
            )
        }

        val bundle =
            runCatching {
                BUNDLE_JSON.decodeFromString(IntegrityBundle.serializer(), rawJson)
            }.getOrElse { err ->
                return Result.failure(
                    IllegalArgumentException(err.message ?: "Malformed integrity bundle JSON"),
                )
            }

        if (bundle.schemaVersion != IntegrityBundle.CURRENT_SCHEMA_VERSION) {
            return Result.failure(
                IllegalArgumentException("Unsupported integrity bundle schema version: ${bundle.schemaVersion}"),
            )
        }

        val validatedPif =
            bundle.pifProfile?.let { profile ->
                PifProfileCodec.validate(profile).getOrElse { return Result.failure(it) }
            }

        for (target in bundle.targets) {
            if (!TargetListCodec.isValidPackageName(target.packageName)) {
                return Result.failure(
                    IllegalArgumentException("Bundle contains invalid target package: ${target.packageName}"),
                )
            }
        }

        val validatedPatch =
            bundle.securityPatch?.let { patch ->
                SecurityPatchValidator.validateConfig(patch, allowSpecialTokens = true)
                    .getOrElse { return Result.failure(it) }
            }

        val keyboxXml = bundle.keyboxXml
        if (keyboxXml != null) {
            val summary = KeyboxXmlValidator.validate(keyboxXml)
            if (!summary.valid) {
                return Result.failure(
                    IllegalArgumentException(summary.parseError ?: "Bundle contains invalid Keybox XML"),
                )
            }
        }

        return Result.success(
            bundle.copy(
                pifProfile = validatedPif,
                securityPatch = validatedPatch,
            ),
        )
    }
}
