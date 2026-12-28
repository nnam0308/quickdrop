package com.example

import android.app.Activity
import android.app.Application
import android.app.KeyguardManager
import android.app.LocaleManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.LocaleList
import android.os.PowerManager
import android.util.Log
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import com.example.ui.IncomingOfferOverlayManager
import com.quickdrop.discovery.BleNearbyManager
import com.quickdrop.discovery.NsdDiscoveryManager
import com.quickdrop.discovery.WifiDirectManager
import com.quickdrop.protocol.AppLanguage
import com.quickdrop.service.FileStorageManager
import com.quickdrop.service.IncomingOfferOverlayBridge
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
    private var mainActivityStartedCount = 0

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)

        IncomingOfferOverlayBridge.onShowIncomingOffer = { offer ->
            if (isScreenOffOrLocked()) {
                wakeScreenBriefly()
                launchLockScreenPopup()
            } else {
                IncomingOfferOverlayManager.show(this, offer)
            }
        }
        IncomingOfferOverlayBridge.onUpdateTransferState = { state ->
            if (!IncomingOfferLockActivity.isActive) {
                IncomingOfferOverlayManager.updateState(this, state)
            }
        }
        IncomingOfferOverlayBridge.onDismissIncomingOffer = {
            IncomingOfferOverlayManager.dismiss(this)
            IncomingOfferLockActivity.dismissIfActive()
        }

        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                if (activity is MainActivity) {
                    mainActivityStartedCount++
                    IncomingOfferOverlayBridge.isAppInForeground = true
                    IncomingOfferOverlayManager.dismiss(this@QuickDropApplication)
                    IncomingOfferLockActivity.dismissIfActive()
                }
            }

            override fun onActivityStopped(activity: Activity) {
                if (activity is MainActivity) {
                    mainActivityStartedCount = (mainActivityStartedCount - 1).coerceAtLeast(0)
                    IncomingOfferOverlayBridge.isAppInForeground = mainActivityStartedCount > 0
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })

        appScope.launch {
            val settings = container.preferences.settingsFlow.first()
            applyAppLanguage(this@QuickDropApplication, settings.language)
        }
    }

    private fun isScreenOffOrLocked(): Boolean {
        val pm = getSystemService(PowerManager::class.java)
        val km = getSystemService(KeyguardManager::class.java)
        val interactive = pm?.isInteractive ?: true
        val locked = km?.isKeyguardLocked ?: false
        return !interactive || locked
    }

    private fun wakeScreenBriefly() {
        runCatching {
            val pm = getSystemService(PowerManager::class.java) ?: return
            @Suppress("DEPRECATION")
            val wakeLock = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                    PowerManager.ACQUIRE_CAUSES_WAKEUP or
                    PowerManager.ON_AFTER_RELEASE,
                "quickdrop:incoming_offer_wake",
            )
            wakeLock.setReferenceCounted(false)
            wakeLock.acquire(15_000L)
        }.onFailure { err ->
            Log.w("QuickDropApp", "Failed to acquire wake lock for incoming offer", err)
        }
    }

    private fun launchLockScreenPopup() {
        runCatching {
            val intent = Intent(this, IncomingOfferLockActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP,
                )
            }
            startActivity(intent)
        }.onFailure { err ->
            Log.w("QuickDropApp", "Failed to launch lock-screen incoming offer activity", err)
        }
    }

    companion object {
        fun applyAppLanguage(application: Application, language: AppLanguage) {
            IncomingOfferOverlayManager.setLanguage(language)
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
