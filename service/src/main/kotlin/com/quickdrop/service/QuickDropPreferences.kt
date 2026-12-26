package com.quickdrop.service

import android.content.Context
import android.os.Build
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.quickdrop.protocol.AppLanguage
import com.quickdrop.protocol.VisibilityMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.quickDropDataStore: DataStore<Preferences> by preferencesDataStore(name = "quickdrop_prefs")

data class UserSettings(
    val deviceName: String,
    val visibilityMode: VisibilityMode,
    val temporaryVisibleUntilEpochMs: Long,
    val saveTreeUri: String?,
    val saveFolderLabel: String?,
    val language: AppLanguage,
    val signedInEmail: String? = null,
) {
    val isCurrentlyVisible: Boolean
        get() = when (visibilityMode) {
            VisibilityMode.ALWAYS -> true
            VisibilityMode.YOUR_DEVICES -> !signedInEmail.isNullOrBlank()
            VisibilityMode.HIDDEN -> false
            VisibilityMode.EVERYONE_10_MIN ->
                temporaryVisibleUntilEpochMs == 0L || System.currentTimeMillis() < temporaryVisibleUntilEpochMs
        }
}

class QuickDropPreferences(private val context: Context) {
    private val keyDeviceName = stringPreferencesKey("device_name")
    private val keyVisibility = stringPreferencesKey("visibility_mode")
    private val keyVisibleUntil = longPreferencesKey("visible_until_ms")
    private val keySaveTreeUri = stringPreferencesKey("save_tree_uri")
    private val keySaveFolderLabel = stringPreferencesKey("save_folder_label")
    private val keyLanguage = stringPreferencesKey("app_language")
    private val keySignedInEmail = stringPreferencesKey("signed_in_email")

    val settingsFlow: Flow<UserSettings> = context.quickDropDataStore.data.map { prefs ->
        val defaultName = defaultDeviceName()
        val vis = prefs[keyVisibility]?.let { runCatching { VisibilityMode.valueOf(it) }.getOrNull() }
            ?: VisibilityMode.EVERYONE_10_MIN
        val lang = AppLanguage.fromTag(prefs[keyLanguage].orEmpty())
        UserSettings(
            deviceName = prefs[keyDeviceName]?.takeIf { it.isNotBlank() } ?: defaultName,
            visibilityMode = vis,
            temporaryVisibleUntilEpochMs = prefs[keyVisibleUntil] ?: 0L,
            saveTreeUri = prefs[keySaveTreeUri],
            saveFolderLabel = prefs[keySaveFolderLabel],
            language = lang,
            signedInEmail = prefs[keySignedInEmail]?.takeIf { it.isNotBlank() },
        )
    }

    suspend fun setDeviceName(name: String) {
        val cleaned = name.trim().take(64).ifEmpty { defaultDeviceName() }
        context.quickDropDataStore.edit { it[keyDeviceName] = cleaned }
    }

    suspend fun setVisibilityMode(mode: VisibilityMode) {
        context.quickDropDataStore.edit { prefs ->
            prefs[keyVisibility] = mode.name
            prefs[keyVisibleUntil] = if (mode == VisibilityMode.EVERYONE_10_MIN) {
                System.currentTimeMillis() + TEN_MINUTES_MS
            } else {
                0L
            }
        }
    }

    suspend fun setSaveDirectory(treeUri: String?, folderLabel: String?) {
        context.quickDropDataStore.edit { prefs ->
            if (treeUri.isNullOrBlank()) {
                prefs.remove(keySaveTreeUri)
                prefs.remove(keySaveFolderLabel)
            } else {
                prefs[keySaveTreeUri] = treeUri
                prefs[keySaveFolderLabel] = folderLabel.orEmpty()
            }
        }
    }

    suspend fun setLanguage(language: AppLanguage) {
        context.quickDropDataStore.edit { it[keyLanguage] = language.tag }
    }

    suspend fun setSignedInEmail(email: String?) {
        val cleaned = email?.trim()?.takeIf { it.isNotBlank() }
        context.quickDropDataStore.edit { prefs ->
            if (cleaned == null) {
                prefs.remove(keySignedInEmail)
                if (prefs[keyVisibility] == VisibilityMode.YOUR_DEVICES.name) {
                    prefs[keyVisibility] = VisibilityMode.EVERYONE_10_MIN.name
                    prefs[keyVisibleUntil] = System.currentTimeMillis() + TEN_MINUTES_MS
                }
            } else {
                prefs[keySignedInEmail] = cleaned
            }
        }
    }

    companion object {
        const val TEN_MINUTES_MS = 10L * 60L * 1000L

        fun defaultDeviceName(): String {
            val model = Build.MODEL?.trim().orEmpty()
            return if (model.isNotEmpty()) model else "Android device"
        }
    }
}
