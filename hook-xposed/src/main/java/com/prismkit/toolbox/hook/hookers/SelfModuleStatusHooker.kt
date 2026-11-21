package com.prismkit.toolbox.hook.hookers

import com.highcapable.kavaref.KavaRef.Companion.resolve
import com.highcapable.yukihookapi.extension.kavaref.hook
import com.highcapable.yukihookapi.hook.entity.YukiBaseHooker
import com.highcapable.yukihookapi.hook.log.YLog
import com.prismkit.toolbox.hook.XposedStatusBridge

/**
 * Self-hooks [XposedStatusBridge.isSelfHooked] inside `com.prismkit.toolbox` so Home diagnostics
 * and the Spoof screen can reliably observe when LSPosed has activated PrismKit.
 */
object SelfModuleStatusHooker : YukiBaseHooker() {
    override fun onHook() {
        val method =
            XposedStatusBridge::class
                .resolve()
                .optional(silent = true)
                .firstMethodOrNull {
                    name = "isSelfHooked"
                    emptyParameters()
                }
        if (method == null) {
            YLog.warn("SelfModuleStatusHooker: could not resolve XposedStatusBridge.isSelfHooked()")
            return
        }
        method.hook {
            intercept(true)
        }
    }
}
