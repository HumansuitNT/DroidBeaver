package com.droidbeaver.app.data

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.droidbeaver.app.model.AppUpdateInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

object AppUpdater {
    const val REPO_OWNER = "HumansuitNT"
    const val REPO_NAME = "DroidBeaver"
    const val CURRENT_VERSION = "4.0.0"
    private const val LATEST_RELEASE_API = "https://api.github.com/repos/$REPO_OWNER/$REPO_NAME/releases/latest"

    fun getInstalledVersionName(context: Context): String {
        return runCatching {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: CURRENT_VERSION
        }.getOrDefault(CURRENT_VERSION)
    }

    suspend fun checkForUpdate(
        context: Context? = null,
        lastKnownTag: String = ""
    ): Result<AppUpdateInfo?> = withContext(Dispatchers.IO) {
        val currentVersion = context?.let { getInstalledVersionName(it) } ?: CURRENT_VERSION
        runCatching {
            val conn = (URL(LATEST_RELEASE_API).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 8000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "DroidBeaver-Android/$CURRENT_VERSION")
            }
            try {
                if (conn.responseCode !in 200..299) {
                    error("GitHub API HTTP ${conn.responseCode}")
                }
                val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val json = JSONObject(body)
                val tag = json.optString("tag_name", "").trim()
                val name = json.optString("name", tag)
                val notes = json.optString("body", "")
                val publishedAt = json.optString("published_at", "")

                var apkUrl = ""
                val assets = json.optJSONArray("assets")
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val asset = assets.optJSONObject(i) ?: continue
                        val assetName = asset.optString("name", "")
                        if (assetName.endsWith(".apk", ignoreCase = true)) {
                            apkUrl = asset.optString("browser_download_url", "")
                            break
                        }
                    }
                }

                if (tag.isBlank() || apkUrl.isBlank()) return@runCatching null

                val releaseIdKey = "$tag|$publishedAt"
                if (lastKnownTag == releaseIdKey) return@runCatching null

                if (isNewerRelease(tag, currentVersion, publishedAt, lastKnownTag)) {
                    AppUpdateInfo(
                        tagName = tag,
                        releaseName = name,
                        body = notes,
                        apkDownloadUrl = apkUrl,
                        publishedAt = publishedAt
                    )
                } else {
                    null
                }
            } finally {
                conn.disconnect()
            }
        }
    }

    internal fun isNewerRelease(
        remoteTag: String,
        currentVersion: String,
        publishedAt: String,
        lastKnownTag: String
    ): Boolean {
        val cleanRemote = remoteTag.trimStart('v', 'V')
        val cleanCurrent = currentVersion.trimStart('v', 'V')

        // Auto-build commit releases (e.g. "latest-commit-abc1234" or "v4.0.0-build.5")
        if (cleanRemote.contains("build", ignoreCase = true) || cleanRemote.contains("commit", ignoreCase = true)) {
            val key = "$remoteTag|$publishedAt"
            return key != lastKnownTag && cleanRemote != cleanCurrent
        }

        val rParts = cleanRemote.substringBefore('-').split('.').mapNotNull { it.toIntOrNull() }
        val cParts = cleanCurrent.substringBefore('-').split('.').mapNotNull { it.toIntOrNull() }
        val maxLen = maxOf(rParts.size, cParts.size)
        for (i in 0 until maxLen) {
            val rv = rParts.getOrElse(i) { 0 }
            val cv = cParts.getOrElse(i) { 0 }
            if (rv > cv) return true
            if (rv < cv) return false
        }
        return false
    }

    suspend fun downloadAndInstallApk(
        context: Context,
        downloadUrl: String,
        onProgress: (Int) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val dir = File(context.cacheDir, "exports")
            if (!dir.exists()) dir.mkdirs()
            val apkFile = File(dir, "droidbeaver_update.apk")

            val conn = (URL(downloadUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", "DroidBeaver-Android/$CURRENT_VERSION")
            }
            try {
                if (conn.responseCode !in 200..299) {
                    error("Ошибка скачивания APK: HTTP ${conn.responseCode}")
                }
                val total = conn.contentLengthLong.coerceAtLeast(1L)
                var downloaded = 0L
                var lastPct = -1
                conn.inputStream.use { input ->
                    apkFile.outputStream().use { output ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            output.write(buf, 0, read)
                            downloaded += read
                            val pct = ((downloaded * 100) / total).toInt().coerceIn(0, 100)
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct)
                            }
                        }
                    }
                }
            } finally {
                conn.disconnect()
            }

            withContext(Dispatchers.Main) {
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
                val installIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(installIntent)
            }
        }
    }
}
