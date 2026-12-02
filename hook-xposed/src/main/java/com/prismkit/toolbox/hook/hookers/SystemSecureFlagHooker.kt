package com.prismkit.toolbox.hook.hookers

import com.highcapable.kavaref.KavaRef.Companion.resolve
import com.highcapable.yukihookapi.extension.kavaref.hookAll
import com.highcapable.yukihookapi.extension.kavaref.toClassOrNull
import com.highcapable.yukihookapi.hook.entity.YukiBaseHooker
import com.highcapable.yukihookapi.hook.log.YLog

/**
 * Removes `FLAG_SECURE` / screen-capture restrictions globally inside `system_server` (`android`)
 * when `disableSecureFlag` is enabled and `System Framework` is ticked in LSPosed Scope.
 *
 * Every target class and method is resolved optionally so OEM ROM variations across Android 12-17
 * never throw inside `system_server`.
 */
object SystemSecureFlagHooker : YukiBaseHooker() {
    override fun onHook() {
        var hookedSites = 0

        hookedSites +=
            hookBooleanFalse(
                className = "com.android.server.wm.WindowState",
                methodName = "isSecureLocked",
            )

        hookedSites +=
            hookBooleanFalse(
                className = "com.android.server.devicepolicy.DevicePolicyCacheImpl",
                methodName = "isScreenCaptureDisallowed",
            )

        hookedSites +=
            hookBooleanFalse(
                className = "com.android.server.wm.WindowManagerService",
                methodName = "notAllowCaptureDisplay",
            )

        YLog.debug("SystemSecureFlagHooker: attached to $hookedSites system_server hook site(s)")
    }

    private fun hookBooleanFalse(
        className: String,
        methodName: String,
    ): Int =
        runCatching {
            val clazz = className.toClassOrNull() ?: return 0
            val methods =
                clazz
                    .resolve()
                    .optional(silent = true)
                    .method { name = methodName }
            if (methods.isEmpty()) return 0
            methods.hookAll {
                before {
                    result = false
                }
            }
            methods.size
        }.onFailure { err ->
            YLog.warn("SystemSecureFlagHooker: failed hooking $className#$methodName: ${err.message}")
        }.getOrDefault(0)
}
