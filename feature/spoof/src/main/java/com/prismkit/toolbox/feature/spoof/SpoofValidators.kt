package com.prismkit.toolbox.feature.spoof

import com.prismkit.toolbox.model.AppSpoofProfile
import com.prismkit.toolbox.model.AutoImportSummary
import com.prismkit.toolbox.model.RemoteAppPropPreset
import com.prismkit.toolbox.model.SpoofValidation
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Validates and formats per-app Build property key/value maps and raw JSON payloads.
 */
object SpoofPropKeyValidator {
    private val PRETTY_JSON =
        Json {
            prettyPrint = true
            ignoreUnknownKeys = true
        }

    fun validateKey(rawKey: String): Result<String> {
        val key = rawKey.trim()
        if (key.isEmpty()) {
            return Result.failure(IllegalArgumentException("Property key cannot be blank"))
        }
        if (!SpoofValidation.isValidBuildPropKey(key)) {
            return Result.failure(
                IllegalArgumentException(
                    "Property key '$rawKey' must use uppercase A-Z, 0-9, or _ (max ${SpoofValidation.MAX_BUILD_PROP_KEY_LENGTH} chars)",
                ),
            )
        }
        return Result.success(key)
    }

    fun validatePropsMap(props: Map<String, String>): Result<Map<String, String>> =
        runCatching {
            val cleaned = linkedMapOf<String, String>()
            for ((rawKey, value) in props) {
                val validKey = validateKey(rawKey).getOrThrow()
                require(SpoofValidation.isValidPropValue(value)) {
                    "Invalid value for property '$validKey'"
                }
                cleaned[validKey] = value
            }
            cleaned
        }

    fun parsePropsJson(rawJson: String): Result<Map<String, String>> =
        runCatching {
            val trimmed = rawJson.trim()
            require(trimmed.isNotEmpty()) { "JSON payload cannot be empty" }
            val element = PRETTY_JSON.parseToJsonElement(trimmed)
            val obj =
                element as? JsonObject
                    ?: throw IllegalArgumentException("Spoof properties must be a JSON object")
            val result = linkedMapOf<String, String>()
            for ((rawKey, value) in obj) {
                val validKey = validateKey(rawKey).getOrThrow()
                if (value is JsonNull) {
                    throw IllegalArgumentException("Property '$validKey' cannot be null")
                }
                val primitive =
                    value as? JsonPrimitive
                        ?: throw IllegalArgumentException("Property '$validKey' must be a JSON primitive")
                val strVal = primitive.content
                require(SpoofValidation.isValidPropValue(strVal)) {
                    "Invalid value for property '$validKey'"
                }
                result[validKey] = strVal
            }
            result
        }

    fun formatPropsJson(props: Map<String, String>): String {
        val obj =
            buildJsonObject {
                for ((key, value) in props) {
                    if (key.isNotBlank()) put(key.trim(), value)
                }
            }
        return PRETTY_JSON.encodeToString(JsonObject.serializer(), obj) + "\n"
    }
}

/**
 * Matches remote `app-props.json` presets against installed device packages and merges valid
 * entries into the existing per-app spoof profile list without dropping custom `systemProps`.
 */
object AppPropsAutoImporter {
    fun mergeAutoImport(
        existingProfiles: List<AppSpoofProfile>,
        installedPackages: Set<String>,
        remotePresets: List<RemoteAppPropPreset>,
    ): Pair<List<AppSpoofProfile>, AutoImportSummary> {
        val mergedByPackage = linkedMapOf<String, AppSpoofProfile>()
        for (existing in existingProfiles) {
            mergedByPackage[existing.packageName] = existing
        }

        val appliedPackages = mutableListOf<String>()
        var skippedInvalid = 0

        for (preset in remotePresets) {
            val pkg = preset.packageName.trim()
            if (!SpoofValidation.isValidPackageName(pkg) || preset.props.isEmpty()) {
                skippedInvalid++
                continue
            }
            val validatedProps =
                SpoofPropKeyValidator.validatePropsMap(preset.props).getOrElse {
                    skippedInvalid++
                    continue
                }
            if (pkg !in installedPackages) {
                continue
            }

            val previous = mergedByPackage[pkg]
            mergedByPackage[pkg] =
                AppSpoofProfile(
                    packageName = pkg,
                    enabled = true,
                    presetName = preset.presetName.ifBlank { previous?.presetName.orEmpty() },
                    props = validatedProps,
                    systemProps = previous?.systemProps.orEmpty(),
                )
            appliedPackages += pkg
        }

        val summary =
            AutoImportSummary(
                matchedCount = appliedPackages.size,
                totalRemoteCount = remotePresets.size,
                appliedPackages = appliedPackages,
                skippedInvalidCount = skippedInvalid,
            )
        return mergedByPackage.values.toList() to summary
    }
}
