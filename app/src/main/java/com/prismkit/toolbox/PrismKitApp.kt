package com.prismkit.toolbox

import android.app.Application
import com.prismkit.toolbox.feature.settings.AppPreferences
import com.prismkit.toolbox.feature.settings.AppPreferencesRepository
import com.prismkit.toolbox.utils.HapticUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class PrismKitApp : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    lateinit var preferencesRepository: AppPreferencesRepository
        private set

    lateinit var initialPreferences: AppPreferences
        private set

    override fun onCreate() {
        super.onCreate()
        preferencesRepository = AppPreferencesRepository.create(this)

        initialPreferences =
            runBlocking(Dispatchers.IO) {
                preferencesRepository.preferencesFlow.first()
            }
        HapticUtil.isAppHapticsEnabled.value = initialPreferences.hapticsEnabled
        HapticUtil.hapticMode.value = initialPreferences.hapticMode

        appScope.launch {
            preferencesRepository.preferencesFlow.collect { prefs ->
                HapticUtil.isAppHapticsEnabled.value = prefs.hapticsEnabled
                HapticUtil.hapticMode.value = prefs.hapticMode
            }
        }
    }
}
