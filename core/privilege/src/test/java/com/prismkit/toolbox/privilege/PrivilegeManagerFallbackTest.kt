package com.prismkit.toolbox.privilege

import com.prismkit.toolbox.model.PrivilegeMode
import com.prismkit.toolbox.model.PrivilegePreference
import com.prismkit.toolbox.model.PrivilegeStatus
import com.prismkit.toolbox.model.RebootTarget
import com.prismkit.toolbox.model.ShellResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivilegeManagerFallbackTest {
    private class FakePrivilegeProvider(
        override val mode: PrivilegeMode,
        var status: PrivilegeStatus,
        var execResult: ShellResult = ShellResult(exitCode = 0),
        var readResult: Result<ByteArray> = Result.success(byteArrayOf()),
    ) : PrivilegeProvider {
        val execCalls = mutableListOf<List<String>>()
        val readCalls = mutableListOf<String>()
        val writeCalls = mutableListOf<Triple<String, ByteArray, String>>()
        val grantedPermissions = mutableListOf<String>()

        override suspend fun detectStatus(): PrivilegeStatus = status

        override suspend fun exec(vararg argv: String): ShellResult {
            execCalls += argv.toList()
            return execResult
        }

        override suspend fun readFile(path: String): Result<ByteArray> {
            readCalls += path
            return readResult
        }

        override suspend fun writeFileAtomic(
            path: String,
            bytes: ByteArray,
            modeOctal: String,
        ): Result<Unit> {
            writeCalls += Triple(path, bytes, modeOctal)
            return Result.success(Unit)
        }

        override suspend fun grantAppPermission(permission: String): Result<Unit> {
            grantedPermissions += permission
            return Result.success(Unit)
        }
    }

    @Test
    fun autoModePrefersRootThenShizukuThenStandard() =
        runTest {
            val root = FakePrivilegeProvider(PrivilegeMode.ROOT, PrivilegeStatus(rootGranted = true))
            val shizuku =
                FakePrivilegeProvider(
                    PrivilegeMode.SHIZUKU,
                    PrivilegeStatus(shizukuInstalled = true, shizukuRunning = true, shizukuAuthorized = true),
                )
            val standard = FakePrivilegeProvider(PrivilegeMode.STANDARD, PrivilegeStatus())

            val manager = PrivilegeManager(root, shizuku, standard, preferenceProvider = { PrivilegePreference.AUTO })

            assertEquals(PrivilegeMode.ROOT, manager.refreshStatus().activeMode)

            root.status = PrivilegeStatus(rootGranted = false)
            assertEquals(PrivilegeMode.SHIZUKU, manager.refreshStatus().activeMode)

            shizuku.status = PrivilegeStatus(shizukuInstalled = true, shizukuRunning = true, shizukuAuthorized = false)
            assertEquals(PrivilegeMode.STANDARD, manager.refreshStatus().activeMode)
        }

    @Test
    fun pinnedPreferenceHonorsSelectionAndFallsBackToStandardWhenMissing() =
        runTest {
            var pref = PrivilegePreference.SHIZUKU
            val root = FakePrivilegeProvider(PrivilegeMode.ROOT, PrivilegeStatus(rootGranted = true))
            val shizuku =
                FakePrivilegeProvider(
                    PrivilegeMode.SHIZUKU,
                    PrivilegeStatus(shizukuInstalled = true, shizukuRunning = true, shizukuAuthorized = true),
                )
            val standard = FakePrivilegeProvider(PrivilegeMode.STANDARD, PrivilegeStatus())

            val manager = PrivilegeManager(root, shizuku, standard, preferenceProvider = { pref })

            assertEquals(PrivilegeMode.SHIZUKU, manager.refreshStatus().activeMode)

            pref = PrivilegePreference.STANDARD
            assertEquals(PrivilegeMode.STANDARD, manager.refreshStatus().activeMode)

            pref = PrivilegePreference.ROOT
            root.status = PrivilegeStatus(rootGranted = false)
            assertEquals(PrivilegeMode.STANDARD, manager.refreshStatus().activeMode)
        }

    @Test
    fun execReadWriteAndGrantPermissionDelegateToHighestAvailableProvider() =
        runTest {
            var pref = PrivilegePreference.SHIZUKU
            val root = FakePrivilegeProvider(PrivilegeMode.ROOT, PrivilegeStatus(rootGranted = false))
            val shizuku =
                FakePrivilegeProvider(
                    PrivilegeMode.SHIZUKU,
                    PrivilegeStatus(shizukuInstalled = true, shizukuRunning = true, shizukuAuthorized = true),
                    execResult = ShellResult(exitCode = 0, stdout = listOf("shizuku-ok")),
                    readResult = Result.success("hello".encodeToByteArray()),
                )
            val standard =
                FakePrivilegeProvider(
                    PrivilegeMode.STANDARD,
                    PrivilegeStatus(),
                    execResult = ShellResult(exitCode = 0, stdout = listOf("std-ok")),
                )

            val manager = PrivilegeManager(root, shizuku, standard, preferenceProvider = { pref })

            assertEquals("shizuku-ok", manager.exec("getenforce").stdoutText)
            assertArrayEquals("hello".encodeToByteArray(), manager.readFile("/sys/fs/selinux/enforce").getOrThrow())
            assertTrue(manager.writeFileAtomic("/data/local/tmp/a.txt", byteArrayOf(1, 2), "0600").isSuccess)
            assertEquals(1, shizuku.writeCalls.size)

            // When pinned to STANDARD while Shizuku is authorized, grantAppPermission still prefers Shizuku.
            pref = PrivilegePreference.STANDARD
            manager.refreshStatus()
            assertEquals("std-ok", manager.exec("id").stdoutText)
            assertTrue(manager.grantAppPermission("android.permission.SYSTEM_ALERT_WINDOW").isSuccess)
            assertEquals(listOf("android.permission.SYSTEM_ALERT_WINDOW"), shizuku.grantedPermissions)
            assertTrue(standard.grantedPermissions.isEmpty())
        }

    @Test
    fun rebootRequiresActiveRootModeAndBuildsExactCommand() =
        runTest {
            var pref = PrivilegePreference.AUTO
            val root = FakePrivilegeProvider(PrivilegeMode.ROOT, PrivilegeStatus(rootGranted = false))
            val shizuku =
                FakePrivilegeProvider(
                    PrivilegeMode.SHIZUKU,
                    PrivilegeStatus(shizukuInstalled = true, shizukuRunning = true, shizukuAuthorized = true),
                )
            val standard = FakePrivilegeProvider(PrivilegeMode.STANDARD, PrivilegeStatus())

            val manager = PrivilegeManager(root, shizuku, standard, preferenceProvider = { pref })

            assertTrue(manager.reboot(RebootTarget.SYSTEM).isFailure)
            assertTrue(root.execCalls.isEmpty())
            assertTrue(shizuku.execCalls.isEmpty())

            root.status = PrivilegeStatus(rootGranted = true)
            pref = PrivilegePreference.SHIZUKU
            assertTrue(manager.reboot(RebootTarget.RECOVERY).isFailure)

            pref = PrivilegePreference.ROOT
            assertTrue(manager.reboot(RebootTarget.SYSTEM).isSuccess)
            assertTrue(manager.reboot(RebootTarget.RECOVERY).isSuccess)
            assertTrue(manager.reboot(RebootTarget.BOOTLOADER).isSuccess)
            assertEquals(
                listOf(
                    listOf("svc", "power", "reboot"),
                    listOf("svc", "power", "reboot", "recovery"),
                    listOf("svc", "power", "reboot", "bootloader"),
                ),
                root.execCalls,
            )
        }

    @Test
    fun enableRootFallbackPermissionsGrantsWriteSettingsAndSecureSettings() =
        runTest {
            val root = FakePrivilegeProvider(PrivilegeMode.ROOT, PrivilegeStatus(rootGranted = false))
            val shizuku = FakePrivilegeProvider(PrivilegeMode.SHIZUKU, PrivilegeStatus())
            val standard = FakePrivilegeProvider(PrivilegeMode.STANDARD, PrivilegeStatus())

            val manager = PrivilegeManager(root, shizuku, standard)

            assertTrue(manager.enableRootFallbackPermissions().isFailure)
            assertTrue(root.grantedPermissions.isEmpty())

            root.status = PrivilegeStatus(rootGranted = true)
            assertTrue(manager.enableRootFallbackPermissions().isSuccess)
            assertEquals(
                listOf(
                    "android.permission.WRITE_SETTINGS",
                    "android.permission.WRITE_SECURE_SETTINGS",
                ),
                root.grantedPermissions,
            )
        }

    @Test
    fun pathOctalAndPermissionValidatorsRejectInjectionAndAllowValidInputs() {
        assertTrue(PrivilegePathValidator.validateReadPath("/sys/fs/selinux/enforce").isSuccess)
        assertTrue(PrivilegePathValidator.validateReadPath("/data/adb/tricky_store/keybox.xml").isSuccess)
        assertTrue(PrivilegePathValidator.validateWritePath("/data/adb/tricky_store/target.txt").isSuccess)
        assertTrue(PrivilegePathValidator.validateWritePath("/data/local/tmp/prism.tmp").isSuccess)
        assertTrue(
            PrivilegePathValidator.isCanonicalPathAllowed(
                "/data/local/tmp",
                PrivilegePathValidator.ALLOWED_WRITE_PREFIXES,
            ),
        )
        assertFalse(
            PrivilegePathValidator.isCanonicalPathAllowed(
                "/system/etc",
                PrivilegePathValidator.ALLOWED_WRITE_PREFIXES,
            ),
        )

        assertFalse(PrivilegePathValidator.validateReadPath("/data/adb/../system/build.prop").isSuccess)
        assertFalse(PrivilegePathValidator.validateReadPath("/data/adb/a\u0000b").isSuccess)
        assertFalse(PrivilegePathValidator.validateReadPath("/data/adb/a\nb").isSuccess)
        assertFalse(PrivilegePathValidator.validateReadPath("/data/adb/foo bar").isSuccess)
        assertFalse(PrivilegePathValidator.validateWritePath("/data/adb/.").isSuccess)
        assertFalse(PrivilegePathValidator.validateWritePath("/data/adb//foo").isSuccess)
        assertFalse(PrivilegePathValidator.validateWritePath("/data/adb/foo;id").isSuccess)
        assertFalse(PrivilegePathValidator.validateWritePath("/system/build.prop").isSuccess)
        assertFalse(PrivilegePathValidator.validateWritePath("relative/path").isSuccess)
        assertFalse(PrivilegePathValidator.validateWritePath("/data/adb/").isSuccess)
        assertFalse(PrivilegePathValidator.validateWritePath("").isSuccess)

        assertTrue(PrivilegePathValidator.validateOctalMode("0644").isSuccess)
        assertTrue(PrivilegePathValidator.validateOctalMode("755").isSuccess)
        assertFalse(PrivilegePathValidator.validateOctalMode("999").isSuccess)
        assertFalse(PrivilegePathValidator.validateOctalMode("0644;id").isSuccess)

        assertTrue(PrivilegePathValidator.validatePermission("android.permission.WRITE_SECURE_SETTINGS").isSuccess)
        assertFalse(PrivilegePathValidator.validatePermission("android.permission.WRITE_SETTINGS;id").isSuccess)
        assertEquals("'a'\\''b'", PrivilegePathValidator.posixShellQuote("a'b"))

        assertEquals(
            listOf("appops", "set", "com.prismkit.toolbox", "WRITE_SETTINGS", "allow"),
            buildPermissionGrantArgv("com.prismkit.toolbox", "android.permission.WRITE_SETTINGS").getOrThrow(),
        )
        assertEquals(
            listOf("appops", "set", "com.prismkit.toolbox", "SYSTEM_ALERT_WINDOW", "allow"),
            buildPermissionGrantArgv("com.prismkit.toolbox", "android.permission.SYSTEM_ALERT_WINDOW").getOrThrow(),
        )
        assertEquals(
            listOf("pm", "grant", "com.prismkit.toolbox", "android.permission.WRITE_SECURE_SETTINGS"),
            buildPermissionGrantArgv("com.prismkit.toolbox", "android.permission.WRITE_SECURE_SETTINGS").getOrThrow(),
        )
    }

    @Test
    fun boundedLineListEnforcesCombinedUtf8Budget() {
        val lines = BoundedLineList(maxBytes = 10)
        lines.add("abcde") // 6 bytes (incl newline)
        lines.add("1234567890") // truncated to <= 4 bytes
        lines.add("ignored")
        assertEquals(2, lines.size)
        assertEquals("abcde", lines[0])
        assertEquals("1234", lines[1])
    }
}
