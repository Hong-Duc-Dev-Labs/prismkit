package com.prismkit.toolbox.privilege

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import com.prismkit.toolbox.model.PrivilegeMode
import com.prismkit.toolbox.model.PrivilegeStatus
import com.prismkit.toolbox.model.ShellResult
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class StandardPrivilegeProvider(
    private val context: Context,
) : PrivilegeProvider {
    override val mode: PrivilegeMode = PrivilegeMode.STANDARD

    override suspend fun detectStatus(): PrivilegeStatus =
        PrivilegeStatus(
            activeMode = PrivilegeMode.STANDARD,
            fallbackWriteSettings = runCatching { Settings.System.canWrite(context) }.getOrDefault(false),
        )

    override suspend fun exec(vararg argv: String): ShellResult =
        withContext(Dispatchers.IO) {
            runBoundedProcess(argv, timeoutSeconds = 5L)
        }

    override suspend fun readFile(path: String): Result<ByteArray> =
        withContext(Dispatchers.IO) {
            val validPath = PrivilegePathValidator.validateReadPath(path).getOrElse { return@withContext Result.failure(it) }
            runCatching {
                File(validPath).inputStream().use { input ->
                    readBoundedBytes(input, MAX_STANDARD_READ_BYTES)
                }
            }
        }

    override suspend fun writeFileAtomic(
        path: String,
        bytes: ByteArray,
        modeOctal: String,
    ): Result<Unit> {
        PrivilegePathValidator.validateWritePath(path).getOrElse { return Result.failure(it) }
        PrivilegePathValidator.validateOctalMode(modeOctal).getOrElse { return Result.failure(it) }
        return Result.failure(
            UnsupportedOperationException("Root or Shizuku privilege is required for privileged file writes"),
        )
    }

    override suspend fun grantAppPermission(permission: String): Result<Unit> {
        val validPerm = PrivilegePathValidator.validatePermission(permission).getOrElse { return Result.failure(it) }
        return Result.failure(
            UnsupportedOperationException("Grant $validPerm via Android Settings in Standard mode"),
        )
    }

    companion object {
        private const val MAX_STANDARD_READ_BYTES = 4 * 1024 * 1024

        fun createManageWriteSettingsIntent(context: Context): Intent =
            createPackageSettingsIntent(context, Settings.ACTION_MANAGE_WRITE_SETTINGS)

        fun createManageOverlayPermissionIntent(context: Context): Intent =
            createPackageSettingsIntent(context, Settings.ACTION_MANAGE_OVERLAY_PERMISSION)

        fun createAppDetailsIntent(context: Context): Intent =
            createPackageSettingsIntent(context, Settings.ACTION_APPLICATION_DETAILS_SETTINGS)

        private fun createPackageSettingsIntent(
            context: Context,
            action: String,
        ): Intent = Intent(action, Uri.parse("package:${context.packageName}"))
    }
}
