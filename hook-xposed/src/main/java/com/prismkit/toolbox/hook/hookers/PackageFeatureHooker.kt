package com.prismkit.toolbox.hook.hookers

import android.content.pm.FeatureInfo
import com.highcapable.kavaref.KavaRef.Companion.resolve
import com.highcapable.yukihookapi.extension.kavaref.hook
import com.highcapable.yukihookapi.extension.kavaref.hookAll
import com.highcapable.yukihookapi.extension.kavaref.toClassOrNull
import com.highcapable.yukihookapi.hook.entity.YukiBaseHooker
import com.highcapable.yukihookapi.hook.log.YLog
import com.prismkit.toolbox.hook.ResolvedSpoofPlan

/**
 * Intercepts `ApplicationPackageManager.hasSystemFeature` overloads (`(String)` and `(String, int)`)
 * and `getSystemAvailableFeatures()` to inject or hide Pixel / Nexus preload system feature flags
 * for the hooked package.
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

        val resolver = apmClass.resolve().optional(silent = true)
        val methods = resolver.method { name = "hasSystemFeature" }

        if (methods.isEmpty()) {
            YLog.warn("PackageFeatureHooker: no hasSystemFeature overloads found in ${plan.packageName}")
        } else {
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

        resolver
            .firstMethodOrNull {
                name = "getSystemAvailableFeatures"
                emptyParameters()
            }?.hook {
                after {
                    @Suppress("UNCHECKED_CAST")
                    val current = result as? Array<FeatureInfo> ?: return@after
                    val filtered =
                        current.filterTo(ArrayList(current.size + plan.forceEnableFeatures.size)) { info ->
                            info.name !in plan.forceDisableFeatures
                        }
                    val existingNames = filtered.mapNotNullTo(HashSet(filtered.size)) { it.name }
                    for (featureName in plan.forceEnableFeatures) {
                        if (featureName !in existingNames) {
                            filtered += FeatureInfo().apply { name = featureName }
                        }
                    }
                    result = filtered.toTypedArray()
                }
            }
    }
}
