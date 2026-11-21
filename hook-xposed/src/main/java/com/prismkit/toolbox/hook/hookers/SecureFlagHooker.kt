package com.prismkit.toolbox.hook.hookers

import android.view.SurfaceView
import android.view.Window
import android.view.WindowManager
import com.highcapable.kavaref.KavaRef.Companion.resolve
import com.highcapable.kavaref.resolver.MethodResolver
import com.highcapable.yukihookapi.extension.kavaref.hook
import com.highcapable.yukihookapi.extension.kavaref.hookAll
import com.highcapable.yukihookapi.extension.kavaref.toClassOrNull
import com.highcapable.yukihookapi.hook.entity.YukiBaseHooker
import com.highcapable.yukihookapi.hook.log.YLog
import com.prismkit.toolbox.hook.ResolvedSpoofPlan

/**
 * Removes `FLAG_SECURE` from [Window.setFlags], [Window.addFlags], [Window.setAttributes],
 * `WindowManagerGlobal.addView` / `updateViewLayout`, and [SurfaceView.setSecure]
 * when `disableSecureFlag` is enabled for the active process.
 */
class SecureFlagHooker(
    private val plan: ResolvedSpoofPlan,
) : YukiBaseHooker() {
    override fun onHook() {
        if (!plan.disableSecureFlag) return

        val windowResolver = Window::class.resolve().optional(silent = true)

        fun stripSecureFlagOnFirstArg(
            method: MethodResolver<*>?,
            signatureLabel: String,
        ) {
            if (method == null) {
                YLog.warn("SecureFlagHooker: $signatureLabel missing in ${plan.packageName}")
                return
            }
            method.hook {
                before {
                    val flags = firstArg().getOrNull<Int>() ?: return@before
                    if ((flags and WindowManager.LayoutParams.FLAG_SECURE) != 0) {
                        firstArg().set(flags and WindowManager.LayoutParams.FLAG_SECURE.inv())
                    }
                }
            }
        }

        stripSecureFlagOnFirstArg(
            method =
                windowResolver.firstMethodOrNull {
                    name = "setFlags"
                    parameters(Int::class, Int::class)
                },
            signatureLabel = "Window.setFlags(int, int)",
        )
        stripSecureFlagOnFirstArg(
            method =
                windowResolver.firstMethodOrNull {
                    name = "addFlags"
                    parameters(Int::class)
                },
            signatureLabel = "Window.addFlags(int)",
        )

        windowResolver
            .firstMethodOrNull {
                name = "setAttributes"
                parameters(WindowManager.LayoutParams::class)
            }?.hook {
                before {
                    stripSecureFlagFromArgs(args)
                }
            }

        "android.view.WindowManagerGlobal"
            .toClassOrNull()
            ?.resolve()
            ?.optional(silent = true)
            ?.apply {
                listOf("addView", "updateViewLayout").forEach { methodName ->
                    method { name = methodName }.hookAll {
                        before {
                            stripSecureFlagFromArgs(args)
                        }
                    }
                }
            }

        val setSecure =
            SurfaceView::class
                .resolve()
                .optional(silent = true)
                .firstMethodOrNull {
                    name = "setSecure"
                    parameters(Boolean::class)
                }
        if (setSecure == null) {
            YLog.warn("SecureFlagHooker: SurfaceView.setSecure(boolean) missing in ${plan.packageName}")
        } else {
            setSecure.hook {
                before {
                    if (firstArg().getOrNull<Boolean>() == true) {
                        firstArg().set(false)
                    }
                }
            }
        }
    }

    private fun stripSecureFlagFromArgs(args: Array<Any?>?) {
        if (args == null) return
        for (arg in args) {
            val lp = arg as? WindowManager.LayoutParams ?: continue
            if ((lp.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0) {
                lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_SECURE.inv()
            }
        }
    }
}
