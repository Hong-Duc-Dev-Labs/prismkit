package com.prismkit.toolbox.hook.hookers

import android.os.Build
import com.highcapable.kavaref.KavaRef.Companion.resolve
import com.highcapable.yukihookapi.extension.kavaref.hook
import com.highcapable.yukihookapi.extension.kavaref.resolver.AndroidHiddenApiBypassResolver
import com.highcapable.yukihookapi.extension.kavaref.toClassOrNull
import com.highcapable.yukihookapi.hook.entity.YukiBaseHooker
import com.highcapable.yukihookapi.hook.log.YLog
import com.prismkit.toolbox.hook.ResolvedSpoofPlan

/**
 * Applies Build / `Build.VERSION` static field overrides and intercepts `android.os.SystemProperties`
 * reads for the hooked target process. Read-only with respect to YukiHook prefs.
 */
class BuildSpoofHooker(
    private val plan: ResolvedSpoofPlan,
) : YukiBaseHooker() {
    override fun onHook() {
        if (!plan.hasBuildOrPropSpoof) return

        if (plan.buildFields.isNotEmpty()) {
            applyStaticFields(Build::class.java, plan.buildFields, "Build")
        }
        if (plan.buildVersionFields.isNotEmpty()) {
            applyStaticFields(Build.VERSION::class.java, plan.buildVersionFields, "Build.VERSION")
        }
        if (plan.systemProperties.isNotEmpty()) {
            hookSystemProperties(plan.systemProperties)
        }
    }

    private fun applyStaticFields(
        targetClass: Class<*>,
        fields: Map<String, String>,
        tag: String,
    ) {
        val resolver =
            targetClass
                .resolve()
                .processor(AndroidHiddenApiBypassResolver())
                .optional(silent = true)
        for ((fieldName, rawValue) in fields) {
            val resolvedField = resolver.firstFieldOrNull { name = fieldName }
            if (resolvedField == null) {
                YLog.warn("BuildSpoofHooker: field $tag.$fieldName not found for ${plan.packageName}")
                continue
            }
            val fieldType = resolvedField.self.type
            val typedValue: Any? =
                when (fieldType) {
                    String::class.java -> rawValue
                    Int::class.javaPrimitiveType, Int::class.javaObjectType -> rawValue.toIntOrNull()
                    else -> null
                }
            if (typedValue == null) {
                YLog.warn("BuildSpoofHooker: incompatible value for $tag.$fieldName (${fieldType.simpleName})")
                continue
            }
            runCatching {
                resolvedField.set(typedValue)
            }.onFailure { err ->
                YLog.warn("BuildSpoofHooker: failed setting $tag.$fieldName: ${err.message}")
            }
        }
    }

    private fun hookSystemProperties(props: Map<String, String>) {
        val sysPropsClass = "android.os.SystemProperties".toClassOrNull()
        if (sysPropsClass == null) {
            YLog.warn("BuildSpoofHooker: android.os.SystemProperties unavailable in ${plan.packageName}")
            return
        }
        val resolver =
            sysPropsClass
                .resolve()
                .processor(AndroidHiddenApiBypassResolver())
                .optional(silent = true)

        fun hookPropLookup(
            methodName: String,
            vararg paramTypes: kotlin.reflect.KClass<*>,
            required: Boolean,
            transform: (String) -> Any?,
        ) {
            val resolved =
                resolver.firstMethodOrNull {
                    name = methodName
                    parameters(*paramTypes)
                }
            if (resolved == null) {
                if (required) {
                    YLog.warn("BuildSpoofHooker: SystemProperties.$methodName(${paramTypes.joinToString { it.simpleName.orEmpty() }}) missing")
                }
                return
            }
            resolved.hook {
                after {
                    val key = firstArg().getOrNull<String>() ?: return@after
                    val raw = props[key] ?: return@after
                    transform(raw)?.let { result = it }
                }
            }
        }

        hookPropLookup("get", String::class, required = true) { it }
        hookPropLookup("get", String::class, String::class, required = true) { it }
        hookPropLookup("getInt", String::class, Int::class, required = false) { it.toIntOrNull() }
        hookPropLookup("getLong", String::class, Long::class, required = false) { it.toLongOrNull() }
        hookPropLookup("getBoolean", String::class, Boolean::class, required = false) { it.toBooleanStrictOrNull() }
    }
}
