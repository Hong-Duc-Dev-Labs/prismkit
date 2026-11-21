package com.prismkit.toolbox.hook

import com.highcapable.yukihookapi.YukiHook

/**
 * Self-hook status bridge read by the PrismKit app process (`HomeViewModel` / `XposedConfigBackend`)
 * and intercepted by [com.prismkit.toolbox.hook.hookers.SelfModuleStatusHooker] when LSPosed is active.
 */
object XposedStatusBridge {
    @JvmStatic
    fun isSelfHooked(): Boolean = false

    @JvmStatic
    fun isModuleActive(): Boolean =
        isSelfHooked() || runCatching { YukiHook.Status.isModuleActive }.getOrDefault(false)

    @JvmStatic
    fun frameworkName(): String? =
        runCatching {
            val name = YukiHook.Status.Executor.name.trim()
            if (name.isEmpty() || name.equals("unknown", ignoreCase = true) || name.equals("invalid", ignoreCase = true)) {
                null
            } else {
                name
            }
        }.getOrNull()

    @JvmStatic
    fun frameworkApiVersion(): Int =
        runCatching { YukiHook.Status.Executor.apiVersion }.getOrDefault(-1)
}
