package com.example

import android.app.Application
import android.app.LocaleManager
import android.os.Build
import android.os.LocaleList
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import com.quickdrop.discovery.BleNearbyManager
import com.quickdrop.discovery.NsdDiscoveryManager
import com.quickdrop.discovery.WifiDirectManager
import com.quickdrop.protocol.AppLanguage
import com.quickdrop.service.FileStorageManager
import com.quickdrop.service.LanTransferClient
import com.quickdrop.service.QuickDropPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class AppContainer(application: Application) {
    val preferences = QuickDropPreferences(application)
    val storageManager = FileStorageManager(application)
    val nsdManager = NsdDiscoveryManager(application)
    val bleManager = BleNearbyManager(application)
    val wifiDirectManager = WifiDirectManager(application)
    val transferClient = LanTransferClient(application, storageManager)
}

class QuickDropApplication : Application() {
    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        appScope.launch {
            val settings = container.preferences.settingsFlow.first()
            applyAppLanguage(this@QuickDropApplication, settings.language)
        }
    }

    companion object {
        fun applyAppLanguage(application: Application, language: AppLanguage) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val lm = application.getSystemService(LocaleManager::class.java)
                val list = if (language.tag.isEmpty()) {
                    LocaleList.getEmptyLocaleList()
                } else {
                    LocaleList.forLanguageTags(language.tag)
                }
                lm?.applicationLocales = list
            } else {
                val compat = if (language.tag.isEmpty()) {
                    LocaleListCompat.getEmptyLocaleList()
                } else {
                    LocaleListCompat.forLanguageTags(language.tag)
                }
                AppCompatDelegate.setApplicationLocales(compat)
            }
        }
    }
}
