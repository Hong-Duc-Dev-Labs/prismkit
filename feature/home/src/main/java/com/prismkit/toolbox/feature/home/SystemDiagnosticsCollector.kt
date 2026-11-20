package com.prismkit.toolbox.feature.home

import android.content.Context
import android.os.Build
import android.provider.Settings
import com.prismkit.toolbox.model.PrivilegeStatus
import com.prismkit.toolbox.model.SelinuxMode
import com.prismkit.toolbox.model.SystemDiagnostics
import com.prismkit.toolbox.privilege.PrivilegeManager
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

open class SystemDiagnosticsCollector(
    private val context: Context,
    private val privilegeManager: PrivilegeManager,
) {
    open suspend fun collect(privilegeStatus: PrivilegeStatus): SystemDiagnostics =
        withContext(Dispatchers.IO) {
            val brand = Build.BRAND.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
            val rawModel = Build.MODEL
            val deviceModel = if (rawModel.contains(brand, ignoreCase = true)) rawModel else "$brand $rawModel"
            val deviceSubtitle = "${Build.DEVICE} • ${Build.HARDWARE}"
            val androidVersion = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
            val securityPatch = Build.VERSION.SECURITY_PATCH

            val selinuxMode = detectSelinuxMode()
            val developerOptionsEnabled = isGlobalSettingEnabled(Settings.Global.DEVELOPMENT_SETTINGS_ENABLED)
            val adbEnabled = isGlobalSettingEnabled(Settings.Global.ADB_ENABLED)

            SystemDiagnostics(
                deviceModel = deviceModel,
                deviceSubtitle = deviceSubtitle,
                androidVersion = androidVersion,
                sdkInt = Build.VERSION.SDK_INT,
                securityPatch = securityPatch,
                selinuxMode = selinuxMode,
                developerOptionsEnabled = developerOptionsEnabled,
                adbEnabled = adbEnabled,
                backendSummary = "${privilegeStatus.activeMode.name} • TrickyStore/PIF (Phase 3) • LSPosed (Phase 4)",
            )
        }

    private fun isGlobalSettingEnabled(key: String): Boolean =
        runCatching {
            Settings.Global.getInt(context.contentResolver, key, 0) != 0
        }.getOrDefault(false)

    private suspend fun detectSelinuxMode(): SelinuxMode {
        val sysfsBytes = privilegeManager.readFile(SELINUX_ENFORCE_PATH).getOrNull()
        val sysfsText = sysfsBytes?.decodeToString()?.trim()
        when (sysfsText) {
            "1" -> return SelinuxMode.ENFORCING
            "0" -> return SelinuxMode.PERMISSIVE
        }

        val shellRes = privilegeManager.exec("getenforce")
        if (shellRes.isSuccess) {
            val out = shellRes.stdout.firstOrNull()?.trim()?.lowercase()
            return when (out) {
                "enforcing" -> SelinuxMode.ENFORCING
                "permissive" -> SelinuxMode.PERMISSIVE
                "disabled" -> SelinuxMode.DISABLED
                else -> SelinuxMode.UNKNOWN
            }
        }
        return SelinuxMode.UNKNOWN
    }

    companion object {
        private const val SELINUX_ENFORCE_PATH = "/sys/fs/selinux/enforce"
    }
}
