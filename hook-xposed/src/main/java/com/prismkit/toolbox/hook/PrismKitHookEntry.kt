package com.prismkit.toolbox.hook

import android.os.Build
import com.highcapable.yukihookapi.YukiHook
import com.highcapable.yukihookapi.annotation.xposed.YukiHookXposed82Entry
import com.highcapable.yukihookapi.hook.factory.configure
import com.highcapable.yukihookapi.hook.factory.encase
import com.highcapable.yukihookapi.hook.log.YLog
import com.highcapable.yukihookapi.hook.xposed.YukiHookXposedModule
import com.prismkit.toolbox.hook.hookers.BuildSpoofHooker
import com.prismkit.toolbox.hook.hookers.PackageFeatureHooker
import com.prismkit.toolbox.hook.hookers.SecureFlagHooker
import com.prismkit.toolbox.hook.hookers.SelfModuleStatusHooker
import com.prismkit.toolbox.hook.hookers.SystemSecureFlagHooker
import com.prismkit.toolbox.model.SpoofPrefsContract
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Isolated YukiHook 1.5.1 Xposed entry point loaded into LSPosed target processes.
 *
 * Host-process reads of `preferences` are strictly read-only per YukiHook 1.5.1 rules.
 */
@YukiHookXposed82Entry(modulePackageName = SpoofPrefsContract.MODULE_PACKAGE_NAME)
object PrismKitHookEntry : YukiHookXposedModule {
    private val systemHooksApplied = AtomicBoolean(false)
    private val hookedPackages = ConcurrentHashMap.newKeySet<String>()

    override fun onInit() =
        configure {
            logging {
                tag = "PrismKitHook"
                enabled = true
                recording = false
                elements(TAG, PRIORITY, PROCESS_NAME, USER_ID)
            }
            debug = false
            dataChannel = false
        }

    override fun onHook() =
        encase {
            loadSystem {
                val prefs = preferences(SpoofPrefsContract.PREFS_NAME)
                val flags =
                    SpoofRuleResolver.decodeFeatureFlags(
                        prefs.getString(SpoofPrefsContract.KEY_FEATURE_FLAGS_JSON, ""),
                    )
                if (!flags.disableSecureFlag) return@loadSystem
                if (!systemHooksApplied.compareAndSet(false, true)) return@loadSystem
                loadHooker(SystemSecureFlagHooker)
            }

            loadApp(SpoofPrefsContract.MODULE_PACKAGE_NAME, SelfModuleStatusHooker)

            loadApp {
                if (packageName == SpoofPrefsContract.MODULE_PACKAGE_NAME || packageName == "android") {
                    return@loadApp
                }
                val prefs = preferences(SpoofPrefsContract.PREFS_NAME)
                val flags =
                    SpoofRuleResolver.decodeFeatureFlags(
                        prefs.getString(SpoofPrefsContract.KEY_FEATURE_FLAGS_JSON, ""),
                    )
                val perAppConfig =
                    SpoofRuleResolver.decodePerAppConfig(
                        prefs.getString(SpoofPrefsContract.KEY_PER_APP_PROFILES_JSON, ""),
                    )

                val plan = SpoofRuleResolver.resolve(packageName, flags, perAppConfig)
                if (plan.isEmpty) return@loadApp
                if (!hookedPackages.add(packageName)) return@loadApp

                if (plan.hasBuildOrPropSpoof) {
                    loadHooker(BuildSpoofHooker(plan))
                }
                if (plan.hasFeatureOverrides) {
                    loadHooker(PackageFeatureHooker(plan))
                }
                if (plan.disableSecureFlag) {
                    loadHooker(SecureFlagHooker(plan))
                }
                YLog.debug(
                    "Loaded PrismKit spoof plan for $packageName " +
                        "(Build.MODEL=${Build.MODEL}, features=+${plan.forceEnableFeatures.size}/-${plan.forceDisableFeatures.size})",
                )
            }
        }
}
