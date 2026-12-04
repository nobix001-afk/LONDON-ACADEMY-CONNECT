package com.example.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.example.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class AppUpdateInfo(
    val versionCode: Int,
    val versionName: String,
    val downloadUrl: String,
    val releaseNotes: String,
    val publishedAt: String,
    val apkSha256: String = "",
    val signingSha1: String = ""
)

sealed interface AppUpdateCheckResult {
    data class UpdateAvailable(val info: AppUpdateInfo) : AppUpdateCheckResult
    data class UpToDate(val currentVersionName: String, val currentVersionCode: Int) : AppUpdateCheckResult
    data class Error(val message: String) : AppUpdateCheckResult
}

object AppUpdateChecker {

    const val VERIFIED_APK_ASSET_URL =
        "https://github.com/nobix001-afk/LONDON-ACADEMY-CONNECT/releases/download/apk-latest/app-debug.apk"
    const val VERIFIED_VERSION_INFO_URL =
        "https://github.com/nobix001-afk/LONDON-ACADEMY-CONNECT/releases/download/apk-latest/version.json"

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    suspend fun checkForUpdate(
        versionInfoUrl: String = BuildConfig.APK_VERSION_INFO_URL,
        fallbackDownloadUrl: String = BuildConfig.APK_UPDATE_URL,
        currentVersionCode: Int = BuildConfig.VERSION_CODE,
        currentVersionName: String = BuildConfig.VERSION_NAME
    ): AppUpdateCheckResult = withContext(Dispatchers.IO) {
        if (versionInfoUrl.isBlank()) {
            return@withContext AppUpdateCheckResult.Error("Update feed URL is not configured.")
        }
        if (!isSecureHttpsUrl(versionInfoUrl)) {
            return@withContext AppUpdateCheckResult.Error("Update feed URL must use HTTPS.")
        }

        try {
            val cacheBustedUrl = if (versionInfoUrl.contains("?")) {
                "$versionInfoUrl&t=${System.currentTimeMillis()}"
            } else {
                "$versionInfoUrl?t=${System.currentTimeMillis()}"
            }

            val request = Request.Builder()
                .url(cacheBustedUrl)
                .cacheControl(CacheControl.FORCE_NETWORK)
                .header("Accept", "application/json")
                .header("User-Agent", "LondonAcademyConnect/${currentVersionName}")
                .build()

            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext AppUpdateCheckResult.Error(
                        "Unable to fetch update info (HTTP ${response.code}). Please try again later."
                    )
                }
                val body = response.body?.string().orEmpty()
                evaluateVersionJson(
                    jsonBody = body,
                    fallbackDownloadUrl = fallbackDownloadUrl,
                    currentVersionCode = currentVersionCode,
                    currentVersionName = currentVersionName
                )
            }
        } catch (e: Exception) {
            val detail = e.localizedMessage?.trim().orEmpty()
            val message = if (detail.isNotEmpty()) {
                "Unable to fetch update info: $detail"
            } else {
                "Unable to fetch update info. Please check your internet connection and try again."
            }
            AppUpdateCheckResult.Error(message)
        }
    }

    fun isSecureHttpsUrl(url: String): Boolean =
        url.trim().startsWith("https://", ignoreCase = true)

    fun isDirectApkHttpsUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (!isSecureHttpsUrl(trimmed)) return false
        val path = runCatching { URI(trimmed).path.orEmpty() }.getOrDefault("")
        return path.endsWith(".apk", ignoreCase = true)
    }

    fun computeSha256(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun verifyApkSha256(actualBytes: ByteArray, expectedSha256: String): Boolean {
        val normalizedExpected = expectedSha256.trim().lowercase()
        if (normalizedExpected.length != 64 || !normalizedExpected.all { it in '0'..'9' || it in 'a'..'f' }) {
            return false
        }
        val actualHash = computeSha256(actualBytes)
        return MessageDigest.isEqual(
            actualHash.toByteArray(Charsets.US_ASCII),
            normalizedExpected.toByteArray(Charsets.US_ASCII)
        )
    }

    suspend fun verifyApkUriSha256(
        context: Context,
        uri: Uri,
        expectedSha256: String
    ): Boolean = withContext(Dispatchers.IO) {
        val normalizedExpected = expectedSha256.trim().lowercase()
        if (normalizedExpected.length != 64 || !normalizedExpected.all { it in '0'..'9' || it in 'a'..'f' }) {
            return@withContext false
        }
        runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
            context.contentResolver.openInputStream(uri)?.use { input ->
                val buffer = ByteArray(16 * 1024)
                var read: Int
                while (input.read(buffer).also { read = it } != -1) {
                    digest.update(buffer, 0, read)
                }
            } ?: return@runCatching false
            val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
            MessageDigest.isEqual(
                actualHash.toByteArray(Charsets.US_ASCII),
                normalizedExpected.toByteArray(Charsets.US_ASCII)
            )
        }.getOrDefault(false)
    }

    internal fun evaluateVersionJson(
        jsonBody: String,
        fallbackDownloadUrl: String,
        currentVersionCode: Int,
        currentVersionName: String
    ): AppUpdateCheckResult {
        val info = parseVersionInfo(jsonBody, fallbackDownloadUrl)
            ?: return AppUpdateCheckResult.Error("Invalid update metadata received.")

        return if (info.versionCode > currentVersionCode) {
            AppUpdateCheckResult.UpdateAvailable(info)
        } else {
            AppUpdateCheckResult.UpToDate(
                currentVersionName = currentVersionName,
                currentVersionCode = currentVersionCode
            )
        }
    }

    internal fun parseVersionInfo(
        jsonBody: String,
        fallbackDownloadUrl: String
    ): AppUpdateInfo? {
        if (jsonBody.isBlank()) return null
        return runCatching {
            val json = JSONObject(jsonBody)
            val versionCode = json.optInt("versionCode", -1)
            if (versionCode <= 0) return null
            val versionName = json.optString("versionName", "").trim().ifBlank { "1.0.$versionCode" }
            val remoteDownloadUrl = json.optString("downloadUrl", "").trim()
            if (remoteDownloadUrl.isNotBlank() && !isSecureHttpsUrl(remoteDownloadUrl)) return null
            val trimmedFallback = fallbackDownloadUrl.trim()
            val resolvedDownloadUrl = when {
                isDirectApkHttpsUrl(remoteDownloadUrl) -> remoteDownloadUrl
                isDirectApkHttpsUrl(trimmedFallback) -> trimmedFallback
                trimmedFallback.isNotBlank() && isSecureHttpsUrl(trimmedFallback) -> trimmedFallback
                else -> VERIFIED_APK_ASSET_URL
            }
            val releaseNotes = json.optString("releaseNotes", "").trim()
                .ifBlank { "New features, improvements, and bug fixes are ready." }
            val publishedAt = json.optString("publishedAt", "").trim()
            val apkSha256 = json.optString("apkSha256", "").trim().lowercase()
            val signingSha1 = json.optString("signingSha1", "").trim()
            AppUpdateInfo(
                versionCode = versionCode,
                versionName = versionName,
                downloadUrl = resolvedDownloadUrl,
                releaseNotes = releaseNotes,
                publishedAt = publishedAt,
                apkSha256 = apkSha256,
                signingSha1 = signingSha1
            )
        }.getOrNull()
    }

    fun openUpdateLink(context: Context, url: String = BuildConfig.APK_UPDATE_URL): Boolean {
        val candidate = url.trim()
        val fallback = BuildConfig.APK_UPDATE_URL.trim()
        val target = when {
            isDirectApkHttpsUrl(candidate) -> candidate
            isDirectApkHttpsUrl(fallback) -> fallback
            else -> VERIFIED_APK_ASSET_URL
        }
        return runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(target)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }
}
