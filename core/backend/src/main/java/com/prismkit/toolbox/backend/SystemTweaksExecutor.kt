package com.prismkit.toolbox.backend

import com.prismkit.toolbox.model.PrivilegeMode
import com.prismkit.toolbox.model.PrivilegeStatus
import com.prismkit.toolbox.model.ShellResult
import com.prismkit.toolbox.model.SpoofValidation
import com.prismkit.toolbox.model.SystemTweakCommand
import com.prismkit.toolbox.model.SystemTweaksState
import com.prismkit.toolbox.privilege.PrivilegeProvider
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Executes privileged system tweaks (`settings put`, `setprop`) through [PrivilegeProvider]
 * with strict input validation and mode gating.
 */
class SystemTweaksExecutor(
    private val privilegeProvider: PrivilegeProvider,
) {
    suspend fun readState(): Result<SystemTweaksState> =
        withContext(Dispatchers.IO) {
            if (!hasSettingsPrivilege(privilegeProvider.detectStatus())) {
                return@withContext Result.success(SystemTweaksState())
            }
            val rotation = readSettingBool("secure", KEY_SHOW_ROTATION_SUGGESTIONS)
            val touches = readSettingBool("system", KEY_SHOW_TOUCHES)
            Result.success(
                SystemTweaksState(
                    showRotationSuggestions = rotation,
                    showTouches = touches,
                ),
            )
        }

    suspend fun readSystemProp(key: String): Result<String?> =
        withContext(Dispatchers.IO) {
            val trimmed = key.trim()
            if (!SpoofValidation.isValidSystemPropKey(trimmed)) {
                return@withContext Result.failure(
                    IllegalArgumentException("Invalid system property key: '$key'"),
                )
            }
            if (!hasSettingsPrivilege(privilegeProvider.detectStatus())) {
                return@withContext Result.failure(
                    SecurityException("Root or Shizuku privilege is required to query getprop"),
                )
            }
            val res = privilegeProvider.exec("getprop", trimmed)
            if (res.isSuccess) {
                Result.success(res.stdout.joinToString("\n").trim().ifEmpty { null })
            } else {
                res.toFailure("getprop")
            }
        }

    suspend fun execute(command: SystemTweakCommand): Result<Unit> =
        withContext(Dispatchers.IO) {
            when (command) {
                is SystemTweakCommand.SetRotationSuggestions ->
                    putSetting("secure", KEY_SHOW_ROTATION_SUGGESTIONS, if (command.enabled) "1" else "0")

                is SystemTweakCommand.SetShowTouches ->
                    putSetting("system", KEY_SHOW_TOUCHES, if (command.enabled) "1" else "0")

                is SystemTweakCommand.SetSystemProp ->
                    executeSetProp(command.key, command.value)
            }
        }

    private suspend fun executeSetProp(
        rawKey: String,
        value: String,
    ): Result<Unit> {
        val key = rawKey.trim()
        if (!SpoofValidation.isValidSystemPropKey(key)) {
            return Result.failure(IllegalArgumentException("Invalid setprop key: '$rawKey'"))
        }
        if (!SpoofValidation.isValidSystemPropValue(value)) {
            return Result.failure(
                IllegalArgumentException(
                    "System property value exceeds ${SpoofValidation.MAX_SYSTEM_PROP_VALUE_BYTES} bytes or contains illegal control characters",
                ),
            )
        }
        val status = privilegeProvider.detectStatus()
        if (status.activeMode != PrivilegeMode.ROOT || !status.rootGranted) {
            return Result.failure(SecurityException("Root access is required to run setprop"))
        }
        val resetpropBin = resolveResetpropBinary()
        if (resetpropBin != null) {
            val res = privilegeProvider.exec(resetpropBin, key, value)
            return if (res.isSuccess) Result.success(Unit) else res.toFailure("resetprop")
        }
        if (key.startsWith("ro.")) {
            return Result.failure(
                IOException("Read-only property '$key' requires resetprop (Magisk/KernelSU/APatch)"),
            )
        }
        val res = privilegeProvider.exec("setprop", key, value)
        return if (res.isSuccess) Result.success(Unit) else res.toFailure("setprop")
    }

    private suspend fun resolveResetpropBinary(): String? {
        val whichRes = privilegeProvider.exec("which", "resetprop")
        if (whichRes.isSuccess) {
            val resolved = whichRes.stdout.firstOrNull()?.trim().orEmpty()
            if (resolved.isNotEmpty()) return resolved
        }
        for (candidate in RESETPROP_CANDIDATES) {
            val testRes = privilegeProvider.exec("test", "-x", candidate)
            if (testRes.isSuccess) return candidate
        }
        return null
    }

    private suspend fun readSettingBool(
        namespace: String,
        key: String,
    ): Boolean? {
        val res = privilegeProvider.exec("settings", "get", namespace, key)
        if (!res.isSuccess) return null
        return when (res.stdout.firstOrNull()?.trim()) {
            "1", "true" -> true
            "0", "false" -> false
            else -> null
        }
    }

    private suspend fun putSetting(
        namespace: String,
        key: String,
        value: String,
    ): Result<Unit> {
        if (!hasSettingsPrivilege(privilegeProvider.detectStatus())) {
            return Result.failure(
                SecurityException("Root or Shizuku privilege is required to modify system settings"),
            )
        }
        val res = privilegeProvider.exec("settings", "put", namespace, key, value)
        return if (res.isSuccess) Result.success(Unit) else res.toFailure("settings put")
    }

    private fun hasSettingsPrivilege(status: PrivilegeStatus): Boolean =
        status.activeMode == PrivilegeMode.ROOT || status.activeMode == PrivilegeMode.SHIZUKU

    private fun <T> ShellResult.toFailure(opName: String): Result<T> =
        Result.failure(IOException(stderrText.ifBlank { "$opName failed with exit code $exitCode" }))

    companion object {
        const val KEY_SHOW_ROTATION_SUGGESTIONS = "show_rotation_suggestions"
        const val KEY_SHOW_TOUCHES = "show_touches"

        private val RESETPROP_CANDIDATES =
            listOf(
                "/data/adb/ksu/bin/resetprop",
                "/data/adb/ap/bin/resetprop",
                "/data/adb/magisk/resetprop",
                "/sbin/resetprop",
                "/system/bin/resetprop",
            )
    }
}
