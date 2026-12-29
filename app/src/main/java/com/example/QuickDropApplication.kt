package com.example

import android.app.Activity
import android.app.Application
import android.app.KeyguardManager
import android.app.LocaleManager
import android.app.UiModeManager
import android.content.ComponentCallbacks2
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.Bundle
import android.os.LocaleList
import android.os.PowerManager
import android.util.Log
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import com.example.ui.ImagePreviewUtils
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
            applyThemeMode(this@QuickDropApplication, settings.themeMode)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (currentThemeMode == ThemeMode.SYSTEM) {
            lastSyncedAlias = null
            syncLauncherIcon(this, ThemeMode.SYSTEM)
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
                level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> {
                ImagePreviewUtils.trimMemory(clearAll = true)
            }
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> {
                ImagePreviewUtils.trimMemory(clearAll = false)
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onLowMemory() {
        super.onLowMemory()
        ImagePreviewUtils.trimMemory(clearAll = true)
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

        private const val ALIAS_SYSTEM = "com.example.MainActivitySystem"
        private const val ALIAS_LIGHT = "com.example.MainActivityLight"
        private const val ALIAS_DARK = "com.example.MainActivityDark"

        @Volatile
        private var currentThemeMode: ThemeMode = ThemeMode.SYSTEM

        @Volatile
        private var lastSyncedAlias: String? = null

        @Volatile
        private var lastAppliedNightMode: Int? = null

        fun applyThemeMode(context: Context, themeMode: ThemeMode) {
            val appCtx = context.applicationContext ?: context
            currentThemeMode = themeMode
            IncomingOfferOverlayManager.setThemeMode(themeMode)

            // 1. Immediately switch launcher alias first so PackageManager broadcasts ACTION_PACKAGE_CHANGED
            //    and launchers flush their cached icon bitmap right away.
            syncLauncherIcon(appCtx, themeMode)

            // 2. Sync Android 12+ app-level night mode so splash screen & cached night-qualified drawables
            //    match immediately.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching {
                    val uiModeManager = appCtx.getSystemService(UiModeManager::class.java) ?: return@runCatching
                    val targetNightMode = when (themeMode) {
                        ThemeMode.LIGHT -> UiModeManager.MODE_NIGHT_NO
                        ThemeMode.DARK -> UiModeManager.MODE_NIGHT_YES
                        ThemeMode.SYSTEM -> UiModeManager.MODE_NIGHT_AUTO
                    }
                    if (lastAppliedNightMode != targetNightMode) {
                        lastAppliedNightMode = targetNightMode
                        uiModeManager.setApplicationNightMode(targetNightMode)
                    }
                }
            }
        }

        private fun isSystemDark(): Boolean {
            val uiMode = Resources.getSystem().configuration.uiMode
            return (uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        }

        private fun syncLauncherIcon(context: Context, themeMode: ThemeMode) {
            val useDarkIcon = when (themeMode) {
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
                ThemeMode.SYSTEM -> isSystemDark()
            }
            val targetAlias = if (useDarkIcon) ALIAS_DARK else ALIAS_LIGHT
            if (lastSyncedAlias == targetAlias) return

            val pm = context.packageManager
            val pkg = context.packageName
            val allAliases = listOf(ALIAS_SYSTEM, ALIAS_LIGHT, ALIAS_DARK)
            val targetComponent = ComponentName(pkg, targetAlias)

            val needsUpdate = allAliases.any { alias ->
                val comp = ComponentName(pkg, alias)
                val state = pm.getComponentEnabledSetting(comp)
                if (alias == targetAlias) {
                    state != PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                } else {
                    // On fresh install, ALIAS_SYSTEM is DEFAULT (manifest enabled=true), so treat DEFAULT on non-target as needing disable
                    state != PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                }
            }

            if (needsUpdate) {
                runCatching {
                    // Enable the target alias FIRST so there is never a gap with zero launcher activities
                    pm.setComponentEnabledSetting(
                        targetComponent,
                        PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                        PackageManager.DONT_KILL_APP,
                    )
                    allAliases.forEach { alias ->
                        if (alias != targetAlias) {
                            pm.setComponentEnabledSetting(
                                ComponentName(pkg, alias),
                                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                                PackageManager.DONT_KILL_APP,
                            )
                        }
                    }
                    lastSyncedAlias = targetAlias
                }.onFailure { err ->
                    Log.w("QuickDropApp", "Failed to switch launcher icon alias", err)
                }
            } else {
                lastSyncedAlias = targetAlias
            }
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
