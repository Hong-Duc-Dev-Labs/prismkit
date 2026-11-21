package com.prismkit.toolbox.hook.hookers

import com.highcapable.kavaref.KavaRef.Companion.resolve
import com.highcapable.yukihookapi.extension.kavaref.hookAll
import com.highcapable.yukihookapi.extension.kavaref.toClassOrNull
import com.highcapable.yukihookapi.hook.entity.YukiBaseHooker
import com.highcapable.yukihookapi.hook.log.YLog
import com.prismkit.toolbox.hook.ResolvedSpoofPlan

/**
 * Intercepts `ApplicationPackageManager.hasSystemFeature` overloads (`(String)` and `(String, int)`)
 * to inject or hide Pixel / Nexus preload system feature flags for the hooked package.
 */
class PackageFeatureHooker(
    private val plan: ResolvedSpoofPlan,
) : YukiBaseHooker() {
    override fun onHook() {
        if (!plan.hasFeatureOverrides) return

        val apmClass = "android.app.ApplicationPackageManager".toClassOrNull()
        if (apmClass == null) {
            YLog.warn("PackageFeatureHooker: ApplicationPackageManager unavailable in ${plan.packageName}")
            return
        }

        val methods =
            apmClass
                .resolve()
                .optional(silent = true)
                .method { name = "hasSystemFeature" }

        if (methods.isEmpty()) {
            YLog.warn("PackageFeatureHooker: no hasSystemFeature overloads found in ${plan.packageName}")
            return
        }

        methods.hookAll {
            after {
                val featureName = firstArg().getOrNull<String>() ?: return@after
                when (featureName) {
                    in plan.forceEnableFeatures -> result = true
                    in plan.forceDisableFeatures -> result = false
                }
            }
        }
    }
}
