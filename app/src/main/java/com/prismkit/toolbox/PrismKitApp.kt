package com.prismkit.toolbox

import android.app.Application
import com.prismkit.toolbox.backend.IntegrityBackend
import com.prismkit.toolbox.backend.RemoteDataSyncService
import com.prismkit.toolbox.backend.SpoofBackend
import com.prismkit.toolbox.backend.TrickyStorePifBackend
import com.prismkit.toolbox.backend.XposedConfigBackend
import com.prismkit.toolbox.feature.overlay.OverlayDependencyProvider
import com.prismkit.toolbox.feature.settings.AppPreferences
import com.prismkit.toolbox.feature.settings.AppPreferencesRepository
import com.prismkit.toolbox.hook.XposedStatusBridge
import com.prismkit.toolbox.model.PrivilegePreference
import com.prismkit.toolbox.privilege.PrivilegeManager
import com.prismkit.toolbox.privilege.RootShellProvider
import com.prismkit.toolbox.privilege.ShizukuProvider
import com.prismkit.toolbox.privilege.StandardPrivilegeProvider
import com.prismkit.toolbox.utils.HapticUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class PrismKitApp :
    Application(),
    OverlayDependencyProvider {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    lateinit var preferencesRepository: AppPreferencesRepository
        private set

    lateinit var initialPreferences: AppPreferences
        private set

    @Volatile
    var currentPreferences: AppPreferences = AppPreferences()
        private set

    private lateinit var rootProvider: RootShellProvider
    private lateinit var shizukuProvider: ShizukuProvider
    private lateinit var standardProvider: StandardPrivilegeProvider

    override lateinit var privilegeManager: PrivilegeManager
        private set

    lateinit var integrityBackend: IntegrityBackend
        private set

    lateinit var spoofBackend: SpoofBackend
        private set

    lateinit var remoteDataSyncService: RemoteDataSyncService
        private set

    override fun onCreate() {
        RootShellProvider.configureDefaultShell()
        super.onCreate()
        preferencesRepository = AppPreferencesRepository.create(this)

        initialPreferences =
            runBlocking(Dispatchers.IO) {
                preferencesRepository.preferencesFlow.first()
            }
        currentPreferences = initialPreferences
        applyHaptics(initialPreferences)

        rootProvider =
            RootShellProvider(
                context = this,
                allowAutoProbe = {
                    val pref = preferencesRepository.latestPreferences.privilegePreference
                    pref == PrivilegePreference.AUTO || pref == PrivilegePreference.ROOT
                },
            )
        shizukuProvider = ShizukuProvider(this)
        standardProvider = StandardPrivilegeProvider(this)
        privilegeManager =
            PrivilegeManager(
                rootProvider = rootProvider,
                shizukuProvider = shizukuProvider,
                standardProvider = standardProvider,
                preferenceProvider = { preferencesRepository.latestPreferences.privilegePreference },
                rootFallbackEnabledProvider = { preferencesRepository.latestPreferences.rootFallbackEnabled },
            )
        val sharedPrivilegeProvider = privilegeManager.asPrivilegeProvider()
        integrityBackend = TrickyStorePifBackend(sharedPrivilegeProvider)
        spoofBackend =
            XposedConfigBackend.create(
                context = this,
                privilegeProvider = sharedPrivilegeProvider,
                hookActiveProvider = { XposedStatusBridge.isModuleActive() },
                frameworkInfoProvider = {
                    XposedStatusBridge.frameworkName() to XposedStatusBridge.frameworkApiVersion()
                },
            )
        remoteDataSyncService = RemoteDataSyncService.create(this)

        appScope.launch {
            preferencesRepository.preferencesFlow.collect { prefs ->
                currentPreferences = prefs
                applyHaptics(prefs)
            }
        }

        appScope.launch {
            shizukuProvider.statusChangeTick.collect { tick ->
                if (tick > 0L) {
                    privilegeManager.refreshStatus()
                }
            }
        }
    }

    private fun applyHaptics(prefs: AppPreferences) {
        HapticUtil.isAppHapticsEnabled.value = prefs.hapticsEnabled
        HapticUtil.hapticMode.value = prefs.hapticMode
    }
}
