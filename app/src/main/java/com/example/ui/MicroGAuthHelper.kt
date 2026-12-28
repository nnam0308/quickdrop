package com.example.ui

import android.accounts.AccountManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class MicroGApkAsset(
    val name: String,
    val sizeBytes: Long,
    val downloadUrl: String,
)

data class MicroGReleaseInfo(
    val versionTag: String,
    val releasePageUrl: String,
    val apkAssets: List<MicroGApkAsset>,
)

object MicroGAuthHelper {
    const val MICROG_RE_PACKAGE = "app.revanced.android.gms"
    const val MICROG_RE_RELEASES_URL = "https://github.com/morpheapp/microg-RE/releases"
    private const val API_LATEST_URL = "https://api.github.com/repos/morpheapp/microg-RE/releases/latest"
    private const val API_RELEASES_URL = "https://api.github.com/repos/morpheapp/microg-RE/releases?per_page=5"

    fun isMicroGReInstalled(context: Context): Boolean = runCatching {
        val pm = context.packageManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(MICROG_RE_PACKAGE, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(MICROG_RE_PACKAGE, 0)
        }
    }.isSuccess

    fun buildSignInIntent(context: Context): Intent {
        val accountManager = AccountManager.get(context)
        val microgAuthenticatorType = accountManager.authenticatorTypes
            .firstOrNull { it.packageName == MICROG_RE_PACKAGE }
            ?.type
            ?: "com.google"

        @Suppress("DEPRECATION")
        return AccountManager.newChooseAccountIntent(
            null,
            null,
            arrayOf(microgAuthenticatorType),
            true,
            null,
            null,
            null,
            null,
        )
    }

    /**
     * Resolves an Intent that opens the Google Account management screen directly inside microG RE
     * (`app.revanced.android.gms`), falling back to microG RE's main Settings activity if no
     * dedicated Accounts activity is exported. Returns `null` if microG RE is not installed.
     */
    fun buildManageAccountIntent(context: Context, signedInEmail: String? = null): Intent? {
        if (!isMicroGReInstalled(context)) return null
        val pm = context.packageManager

        val exportedActivities = runCatching {
            val flags = PackageManager.GET_ACTIVITIES
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(MICROG_RE_PACKAGE, PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(MICROG_RE_PACKAGE, flags)
            }
            info.activities.orEmpty().filter { it.exported }
        }.getOrDefault(emptyList())

        val preferredAccountActivity = exportedActivities
            .firstOrNull { act ->
                val lower = act.name.lowercase()
                (lower.endsWith(".accountsactivity") ||
                    lower.endsWith(".googleaccountsactivity") ||
                    lower.endsWith(".accountactivity") ||
                    lower.endsWith(".manageaccountsactivity"))
            }
            ?: exportedActivities.firstOrNull { act ->
                val lower = act.name.lowercase()
                lower.contains("account") &&
                    !lower.contains("login") &&
                    !lower.contains("add") &&
                    !lower.contains("webview") &&
                    !lower.contains("oauth") &&
                    !lower.contains("consent") &&
                    !lower.contains("askpermission") &&
                    !lower.contains("settings")
            }

        if (preferredAccountActivity != null) {
            return Intent().apply {
                setClassName(MICROG_RE_PACKAGE, preferredAccountActivity.name)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (!signedInEmail.isNullOrBlank()) {
                    putExtra("account_name", signedInEmail)
                    putExtra("extra.accountName", signedInEmail)
                }
            }
        }

        // Fallback: open microG RE Settings directly (where Google Accounts management lives)
        return pm.getLaunchIntentForPackage(MICROG_RE_PACKAGE)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    suspend fun fetchLatestMicroGRelease(): Result<MicroGReleaseInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val latestJson = runCatching { JSONObject(httpGet(API_LATEST_URL)) }.getOrNull()
            val latestParsed = latestJson?.let { parseRelease(it) }
            if (latestParsed != null && latestParsed.apkAssets.isNotEmpty()) {
                return@runCatching latestParsed
            }

            val listArray = JSONArray(httpGet(API_RELEASES_URL))
            for (i in 0 until listArray.length()) {
                val parsed = parseRelease(listArray.getJSONObject(i))
                if (parsed.apkAssets.isNotEmpty()) {
                    return@runCatching parsed
                }
            }

            latestParsed ?: MicroGReleaseInfo(
                versionTag = "",
                releasePageUrl = MICROG_RE_RELEASES_URL,
                apkAssets = emptyList(),
            )
        }
    }

    private fun parseRelease(obj: JSONObject): MicroGReleaseInfo {
        val tag = obj.optString("tag_name").ifBlank { obj.optString("name") }
        val htmlUrl = obj.optString("html_url").ifBlank { MICROG_RE_RELEASES_URL }
        val assetsJson = obj.optJSONArray("assets") ?: JSONArray()
        val apks = mutableListOf<MicroGApkAsset>()
        for (i in 0 until assetsJson.length()) {
            val asset = assetsJson.getJSONObject(i)
            val name = asset.optString("name")
            val downloadUrl = asset.optString("browser_download_url")
            if (name.endsWith(".apk", ignoreCase = true) && downloadUrl.isNotBlank()) {
                apks.add(
                    MicroGApkAsset(
                        name = name,
                        sizeBytes = asset.optLong("size", 0L),
                        downloadUrl = downloadUrl,
                    )
                )
            }
        }
        return MicroGReleaseInfo(
            versionTag = tag,
            releasePageUrl = htmlUrl,
            apkAssets = apks,
        )
    }

    private fun httpGet(urlString: String): String {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 10_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "QuickDrop-Android")
        }
        return try {
            val code = conn.responseCode
            if (code !in 200..299) {
                error("HTTP $code")
            }
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}
