package com.prismkit.toolbox.model

import kotlinx.serialization.Serializable

/**
 * Core application identity and privilege capabilities shared across PrismKit modules.
 */
object PrismKitInfo {
    const val APP_NAME = "PrismKit"
    const val APPLICATION_ID = "com.prismkit.toolbox"
    const val VERSION_NAME = "0.1.0-alpha01"
}

@Serializable
enum class PrivilegeMode {
    STANDARD,
    SHIZUKU,
    ROOT,
}
