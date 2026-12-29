package com.example

import android.app.Activity
import android.app.Application
import android.app.KeyguardManager
import android.app.LocaleManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.content.res.Resources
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
import com.quickdrop.protocol.ThemeMode
import com.quickdrop.service.FileStorageManager
import com.quickdrop.service.IncomingOfferOverlayBridge
import com.quickdrop.service.LanTransferClient
import com.quickdrop.service.QuickDropPreferences
import java.util.Locale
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
            applyAppLanguage(this@QuickDropApplication, settings.languageTag)
            applyThemeMode(settings.themeMode)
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
        private const val LOCALE_CACHE_PREFS = "quickdrop_locale_cache"
        private const val LOCALE_CACHE_KEY = "tag"

        fun applyThemeMode(themeMode: ThemeMode) {
            IncomingOfferOverlayManager.setThemeMode(themeMode)
        }

        fun getCachedLanguageTag(context: Context): String {
            return context.getSharedPreferences(LOCALE_CACHE_PREFS, Context.MODE_PRIVATE)
                .getString(LOCALE_CACHE_KEY, "")
                .orEmpty()
                .trim()
        }

        /**
         * Wraps an Activity base context with the user's selected locale on Android 8–12 (API 26–32),
         * because [androidx.activity.ComponentActivity] does not automatically apply
         * [AppCompatDelegate.setApplicationLocales] without AppCompatActivity.
         */
        fun wrapContextWithLanguage(base: Context): Context {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return base
            val tag = getCachedLanguageTag(base)
            if (tag.isEmpty()) return base
            val locale = Locale.forLanguageTag(tag)
            Locale.setDefault(locale)
            val config = Configuration(base.resources.configuration)
            config.setLocale(locale)
            config.setLayoutDirection(locale)
            return base.createConfigurationContext(config)
        }

        fun applyAppLanguage(application: Application, languageTag: String) {
            val cleaned = languageTag.trim()
            application.getSharedPreferences(LOCALE_CACHE_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(LOCALE_CACHE_KEY, cleaned)
                .apply()
            IncomingOfferOverlayManager.setLanguage(cleaned)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val lm = application.getSystemService(LocaleManager::class.java)
                val currentTags = lm?.applicationLocales?.toLanguageTags().orEmpty()
                val desired = if (cleaned.isEmpty()) {
                    LocaleList.getEmptyLocaleList()
                } else {
                    LocaleList.forLanguageTags(cleaned)
                }
                if (currentTags != desired.toLanguageTags()) {
                    lm?.applicationLocales = desired
                }
            } else {
                val compat = if (cleaned.isEmpty()) {
                    LocaleListCompat.getEmptyLocaleList()
                } else {
                    LocaleListCompat.forLanguageTags(cleaned)
                }
                if (cleaned.isNotEmpty()) {
                    Locale.setDefault(Locale.forLanguageTag(cleaned))
                } else {
                    Locale.setDefault(Resources.getSystem().configuration.locales[0])
                }
                AppCompatDelegate.setApplicationLocales(compat)
            }
        }
    }
}
