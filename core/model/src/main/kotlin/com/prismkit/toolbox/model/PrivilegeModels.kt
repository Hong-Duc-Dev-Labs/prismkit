package com.prismkit.toolbox.model

import kotlinx.serialization.Serializable

@Serializable
enum class PrivilegeMode {
    STANDARD,
    SHIZUKU,
    ROOT,
}

@Serializable
enum class PrivilegePreference {
    AUTO,
    ROOT,
    SHIZUKU,
    STANDARD,
}

@Serializable
data class PrivilegeStatus(
    val activeMode: PrivilegeMode = PrivilegeMode.STANDARD,
    val rootGranted: Boolean = false,
    val shizukuInstalled: Boolean = false,
    val shizukuRunning: Boolean = false,
    val shizukuAuthorized: Boolean = false,
    val fallbackWriteSettings: Boolean = false,
    val rootFallbackEnabled: Boolean = false,
)

@Serializable
data class ShellResult(
    val exitCode: Int,
    val stdout: List<String> = emptyList(),
    val stderr: List<String> = emptyList(),
) {
    val isSuccess: Boolean
        get() = exitCode == 0

    val stdoutText: String
        get() = stdout.joinToString("\n")

    val stderrText: String
        get() = stderr.joinToString("\n")
}
