package com.droidbeaver.app.data

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.droidbeaver.app.model.AppUpdateInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

object AppUpdater {
    const val REPO_OWNER = "HumansuitNT"
    const val REPO_NAME = "DroidBeaver"
    val CURRENT_VERSION: String
        get() = com.droidbeaver.app.BuildConfig.VERSION_NAME
    const val isSelfUpdateSupported = true
    private const val LATEST_RELEASE_API = "https://api.github.com/repos/$REPO_OWNER/$REPO_NAME/releases/latest"
    private const val EXPECTED_RELEASE_TAG_PREFIX = "https://github.com/$REPO_OWNER/$REPO_NAME/releases/tag/"
    private val VALID_TAG_REGEX = Regex("^[A-Za-z0-9._-]+$")
    private val SHA256_LINE_REGEX = Regex("""^([0-9a-fA-F]{64})(?:\s+\*?(.+))?$""")
    private const val MAX_API_JSON_BYTES = 1 * 1024 * 1024
    private const val MAX_SHA256_BYTES = 4 * 1024
    private const val MAX_APK_BYTES = 100L * 1024L * 1024L

    private val ALLOWED_DOWNLOAD_HOSTS = setOf(
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com"
    )

    private val sha256UrlByApkUrl = ConcurrentHashMap<String, String>()
    private val updateMutex = Mutex()

    private fun readBoundedUtf8(input: InputStream, maxBytes: Int, label: String): String {
        val baos = ByteArrayOutputStream()
        val buf = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buf)
            if (read < 0) break
            total += read
            if (total > maxBytes) {
                throw IOException("$label превышает допустимый размер ($maxBytes байт)")
            }
            baos.write(buf, 0, read)
        }
        return baos.toString(Charsets.UTF_8.name())
    }

    fun getInstalledVersionName(context: Context): String {
        return runCatching {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: CURRENT_VERSION
        }.getOrDefault(CURRENT_VERSION)
    }

    fun canRequestPackageInstalls(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun openUnknownAppSourcesSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    internal fun validateDownloadUrl(rawUrl: String): URL {
        val url = URL(rawUrl)
        require(url.protocol.equals("https", ignoreCase = true)) {
            "Разрешены только HTTPS-ссылки для обновлений"
        }
        require(url.userInfo.isNullOrBlank()) {
            "Ссылки обновлений с учетными данными запрещены"
        }
        require(url.port == -1 || url.port == 443) {
            "Недопустимый порт загрузки обновления: ${url.port}"
        }
        val host = url.host.lowercase()
        require(host in ALLOWED_DOWNLOAD_HOSTS) {
            "Недоверенный хост загрузки обновления: $host"
        }
        if (host == "github.com") {
            require(
                url.path.startsWith("/$REPO_OWNER/$REPO_NAME/releases/download/") &&
                    !url.path.contains("..")
            ) {
                "Недопустимый путь загрузки обновления на github.com: ${url.path}"
            }
        }
        return url
    }

    private fun openValidatedConnection(rawUrl: String, connectTimeoutMs: Int, readTimeoutMs: Int): HttpURLConnection {
        var currentUrl = rawUrl
        for (hop in 0 until 5) {
            val validated = validateDownloadUrl(currentUrl)
            val conn = (validated.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                setRequestProperty("User-Agent", "DroidBeaver-Android/$CURRENT_VERSION")
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                require(!location.isNullOrBlank()) { "Пустой redirect при загрузке обновления" }
                currentUrl = URL(validated, location).toString()
                continue
            }
            return conn
        }
        error("Слишком много перенаправлений при загрузке обновления")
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
                if (conn.responseCode == HttpURLConnection.HTTP_NOT_FOUND) {
                    return@runCatching null
                }
                if (conn.responseCode == HttpURLConnection.HTTP_FORBIDDEN || conn.responseCode == 429) {
                    return@runCatching checkForUpdateViaRedirect(currentVersion, lastKnownTag)
                }
                if (conn.responseCode !in 200..299) {
                    error("GitHub API HTTP ${conn.responseCode}")
                }
                if (conn.contentLengthLong > MAX_API_JSON_BYTES) {
                    throw IOException("Ответ GitHub API превышает допустимый размер 1 МБ")
                }
                val body = conn.inputStream.use { readBoundedUtf8(it, MAX_API_JSON_BYTES, "Ответ GitHub API") }
                val json = JSONObject(body)
                val tag = json.optString("tag_name", "").trim()
                val name = json.optString("name", tag)
                val notes = json.optString("body", "")
                val publishedAt = json.optString("published_at", "")

                var apkName = ""
                var apkUrl = ""
                var sha256Url: String? = null
                val assets = json.optJSONArray("assets")
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val asset = assets.optJSONObject(i) ?: continue
                        val assetName = asset.optString("name", "")
                        val downloadUrl = asset.optString("browser_download_url", "")
                        if (apkUrl.isBlank() && assetName.endsWith(".apk", ignoreCase = true)) {
                            apkName = assetName
                            apkUrl = downloadUrl
                        }
                    }
                    for (i in 0 until assets.length()) {
                        val asset = assets.optJSONObject(i) ?: continue
                        val assetName = asset.optString("name", "")
                        val downloadUrl = asset.optString("browser_download_url", "")
                        if (assetName.equals("$apkName.sha256", ignoreCase = true) ||
                            (sha256Url == null && assetName.endsWith(".sha256", ignoreCase = true))
                        ) {
                            sha256Url = downloadUrl
                        }
                    }
                }

                if (tag.isBlank() || apkUrl.isBlank()) return@runCatching null
                validateDownloadUrl(apkUrl)
                if (!sha256Url.isNullOrBlank()) {
                    validateDownloadUrl(sha256Url)
                    sha256UrlByApkUrl[apkUrl] = sha256Url
                }

                if (isNewerRelease(tag, currentVersion, publishedAt, lastKnownTag)) {
                    AppUpdateInfo(
                        tagName = tag,
                        releaseName = name,
                        body = notes,
                        apkDownloadUrl = apkUrl,
                        publishedAt = publishedAt,
                        sha256DownloadUrl = sha256Url
                    )
                } else {
                    null
                }
            } finally {
                conn.disconnect()
            }
        }
    }

    /**
     * Fallback when api.github.com hits the 60 req/hr unauthenticated IP rate limit (HTTP 403/429).
     * Resolves the redirect of https://github.com/<owner>/<repo>/releases/latest -> .../tag/<tag>.
     */
    private fun checkForUpdateViaRedirect(
        currentVersion: String,
        lastKnownTag: String
    ): AppUpdateInfo? {
        val latestPage = "https://github.com/$REPO_OWNER/$REPO_NAME/releases/latest"
        val conn = (URL(latestPage).openConnection() as HttpURLConnection).apply {
            requestMethod = "HEAD"
            instanceFollowRedirects = false
            connectTimeout = 8000
            readTimeout = 8000
            setRequestProperty("User-Agent", "DroidBeaver-Android/$CURRENT_VERSION")
        }
        return try {
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_NOT_FOUND) return null
            val location = conn.getHeaderField("Location").orEmpty()
            if (code !in 300..399 || location.isBlank()) {
                error("GitHub API HTTP 403 (rate limit), fallback HTTP $code")
            }
            val resolvedLocation = URL(URL(latestPage), location).toString()
            val resolvedPath = URL(resolvedLocation).path
            if (resolvedPath.equals("/$REPO_OWNER/$REPO_NAME/releases", ignoreCase = true) ||
                resolvedPath.equals("/$REPO_OWNER/$REPO_NAME/releases/", ignoreCase = true)
            ) {
                return null
            }
            if (!resolvedLocation.startsWith(EXPECTED_RELEASE_TAG_PREFIX)) {
                throw SecurityException("Недоверенный redirect при проверке обновлений: $resolvedLocation")
            }
            val tag = resolvedLocation.removePrefix(EXPECTED_RELEASE_TAG_PREFIX)
                .substringBefore('?')
                .substringBefore('#')
                .trim()
            if (tag.isBlank() || !VALID_TAG_REGEX.matches(tag)) {
                throw SecurityException("Некорректный тег релиза в redirect: $tag")
            }
            val apkUrl = "https://github.com/$REPO_OWNER/$REPO_NAME/releases/download/$tag/DroidBeaver-$tag.apk"
            val sha256Url = "$apkUrl.sha256"
            validateDownloadUrl(apkUrl)
            validateDownloadUrl(sha256Url)
            sha256UrlByApkUrl[apkUrl] = sha256Url

            if (isNewerRelease(tag, currentVersion, "", lastKnownTag)) {
                AppUpdateInfo(
                    tagName = tag,
                    releaseName = "DroidBeaver Pro $tag",
                    body = "",
                    apkDownloadUrl = apkUrl,
                    publishedAt = "",
                    sha256DownloadUrl = sha256Url
                )
            } else {
                null
            }
        } finally {
            conn.disconnect()
        }
    }

    internal fun isNewerRelease(
        remoteTag: String,
        currentVersion: String,
        publishedAt: String,
        lastKnownTag: String
    ): Boolean {
        val cleanRemote = remoteTag.trimStart('v', 'V').trim()
        val cleanCurrent = currentVersion.trimStart('v', 'V').trim()
        if (cleanRemote.equals(cleanCurrent, ignoreCase = true)) return false

        val rParts = cleanRemote.substringBefore('-').split('.').mapNotNull { it.toIntOrNull() }
        val cParts = cleanCurrent.substringBefore('-').split('.').mapNotNull { it.toIntOrNull() }
        val maxLen = maxOf(rParts.size, cParts.size)
        for (i in 0 until maxLen) {
            val rv = rParts.getOrElse(i) { 0 }
            val cv = cParts.getOrElse(i) { 0 }
            if (rv > cv) return true
            if (rv < cv) return false
        }

        // Same base semver (e.g. 5.1.0): compare -build.<N> numerically
        val buildRegex = Regex("""build\.(\d+)""", RegexOption.IGNORE_CASE)
        val remoteBuild = buildRegex.find(cleanRemote)?.groupValues?.get(1)?.toIntOrNull()
        val currentBuild = buildRegex.find(cleanCurrent)?.groupValues?.get(1)?.toIntOrNull()
        if (remoteBuild != null && currentBuild != null) {
            return remoteBuild > currentBuild
        }
        if (remoteBuild != null && currentBuild == null) {
            // Installed a plain local build (e.g. 5.1.0) vs CI build tag (v5.1.0-build.N)
            return true
        }
        return false
    }

    suspend fun downloadAndInstallApk(
        context: Context,
        downloadUrl: String,
        sha256DownloadUrl: String? = null,
        onProgress: (Int) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (!updateMutex.tryLock()) {
            return@withContext Result.failure(IllegalStateException("Загрузка обновления уже выполняется."))
        }
        try {
            runCatching {
                val validatedApkUrl = validateDownloadUrl(downloadUrl)

                if (!canRequestPackageInstalls(context)) {
                    withContext(Dispatchers.Main) {
                        openUnknownAppSourcesSettings(context)
                    }
                    throw SecurityException(
                        "Разрешите установку из неизвестных источников для DroidBeaver и повторите обновление."
                    )
                }

                val resolvedShaUrl = sha256DownloadUrl?.takeIf { it.isNotBlank() } ?: sha256UrlByApkUrl[downloadUrl]
                if (resolvedShaUrl.isNullOrBlank()) {
                    throw SecurityException(
                        "Отсутствует файл контрольной суммы .sha256 — установка обновления отменена."
                    )
                }
                val expectedApkName = validatedApkUrl.path.substringAfterLast('/')
                val expectedSha256 = fetchExpectedSha256(resolvedShaUrl, expectedApkName)

                val dir = File(context.cacheDir, "updates")
                if (!dir.exists()) dir.mkdirs()
                val tmpFile = File(dir, "droidbeaver_update.apk.tmp")
                val apkFile = File(dir, "droidbeaver_update.apk")
                runCatching { tmpFile.delete() }

                val digest = MessageDigest.getInstance("SHA-256")
                val conn = openValidatedConnection(downloadUrl, 15_000, 30_000)
                try {
                    if (conn.responseCode !in 200..299) {
                        error("Ошибка скачивания APK: HTTP ${conn.responseCode}")
                    }
                    val contentLength = conn.contentLengthLong
                    if (contentLength > MAX_APK_BYTES) {
                        throw IOException("Размер APK превышает допустимый лимит 100 МБ")
                    }
                    var downloaded = 0L
                    var lastPct = Int.MIN_VALUE
                    conn.inputStream.use { input ->
                        tmpFile.outputStream().use { output ->
                            val buf = ByteArray(16 * 1024)
                            while (true) {
                                val read = input.read(buf)
                                if (read < 0) break
                                if (read == 0) continue
                                downloaded += read
                                if (downloaded > MAX_APK_BYTES) {
                                    throw IOException("Размер APK превышает допустимый лимит 100 МБ")
                                }
                                output.write(buf, 0, read)
                                digest.update(buf, 0, read)
                                val pct = if (contentLength > 0L) {
                                    ((downloaded * 100) / contentLength).toInt().coerceIn(0, 100)
                                } else {
                                    -1
                                }
                                if (pct != lastPct) {
                                    lastPct = pct
                                    onProgress(pct)
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    runCatching { tmpFile.delete() }
                    throw e
                } finally {
                    conn.disconnect()
                }

                val actualSha256 = digest.digest().joinToString("") { "%02x".format(it) }
                if (!actualSha256.equals(expectedSha256, ignoreCase = true)) {
                    runCatching { tmpFile.delete() }
                    throw SecurityException("Контрольная сумма SHA-256 скачанного APK не совпадает!")
                }

                if (apkFile.exists()) {
                    runCatching { apkFile.delete() }
                }
                if (!tmpFile.renameTo(apkFile)) {
                    try {
                        tmpFile.copyTo(apkFile, overwrite = true)
                    } finally {
                        runCatching { tmpFile.delete() }
                    }
                }

                try {
                    verifyApkIntegrity(context, apkFile)
                } catch (e: Exception) {
                    runCatching { apkFile.delete() }
                    throw e
                }

                withContext(Dispatchers.Main) {
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
                    val installIntent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "application/vnd.android.package-archive")
                        clipData = ClipData.newRawUri("", uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(installIntent)
                }
            }
        } finally {
            updateMutex.unlock()
        }
    }

    internal fun parseExpectedSha256(text: String, expectedApkFileName: String?): String {
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val parsed = lines.mapNotNull { line ->
            SHA256_LINE_REGEX.matchEntire(line)?.let { m ->
                val hash = m.groupValues[1].lowercase()
                val fileToken = m.groupValues[2].trim().substringAfterLast('/').substringAfterLast('\\')
                hash to fileToken
            }
        }
        require(parsed.isNotEmpty()) { "Некорректный формат файла .sha256" }
        if (!expectedApkFileName.isNullOrBlank()) {
            val matched = parsed.firstOrNull { it.second.equals(expectedApkFileName, ignoreCase = true) }
            if (matched != null) return matched.first
        }
        if (parsed.size == 1 && (parsed.first().second.isEmpty() || expectedApkFileName.isNullOrBlank() || lines.size == 1)) {
            return parsed.first().first
        }
        throw SecurityException("В файле .sha256 не найдена контрольная сумма для $expectedApkFileName")
    }

    private fun fetchExpectedSha256(shaUrl: String, expectedApkFileName: String?): String {
        val conn = openValidatedConnection(shaUrl, 10_000, 10_000)
        try {
            if (conn.responseCode !in 200..299) {
                error("Не удалось загрузить файл контрольной суммы SHA-256: HTTP ${conn.responseCode}")
            }
            if (conn.contentLengthLong > MAX_SHA256_BYTES) {
                throw IOException("Файл .sha256 превышает допустимый размер 4 КБ")
            }
            val text = conn.inputStream.use { readBoundedUtf8(it, MAX_SHA256_BYTES, "Файл .sha256") }.trim()
            return parseExpectedSha256(text, expectedApkFileName)
        } finally {
            conn.disconnect()
        }
    }

    private fun verifyApkIntegrity(context: Context, apkFile: File) {
        val pm = context.packageManager
        val installedInfo = getInstalledPackageInfo(pm, context.packageName)
        val archiveInfo = getArchivePackageInfo(pm, apkFile.absolutePath)
            ?: throw SecurityException("Не удалось проверить пакет скачанного APK!")
        if (archiveInfo.packageName != context.packageName) {
            throw SecurityException("Идентификатор пакета скачанного APK не совпадает с установленным!")
        }
        val installedCode = getVersionCode(installedInfo)
        val archiveCode = getVersionCode(archiveInfo)
        if (archiveCode < installedCode) {
            throw SecurityException(
                "Версия скачанного APK ($archiveCode) ниже установленной ($installedCode) — откат запрещён!"
            )
        }
        if (!verifySigningLineage(installedInfo, archiveInfo)) {
            throw SecurityException("Подпись скачанного APK не совпадает с установленным приложением!")
        }
    }

    @Suppress("DEPRECATION")
    private fun getVersionCode(info: PackageInfo): Long {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            info.versionCode.toLong()
        }
    }

    @Suppress("DEPRECATION")
    private fun verifySigningLineage(installedInfo: PackageInfo, archiveInfo: PackageInfo): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val installedSigning = installedInfo.signingInfo ?: return false
            val archiveSigning = archiveInfo.signingInfo ?: return false
            val installedCurrent = digestSignatures(installedSigning.apkContentsSigners)
            val archiveCurrent = digestSignatures(archiveSigning.apkContentsSigners)
            if (installedCurrent.isEmpty() || archiveCurrent.isEmpty()) return false
            if (installedSigning.hasMultipleSigners() || archiveSigning.hasMultipleSigners()) {
                return installedCurrent == archiveCurrent
            }
            val installedHistory = digestSignatures(installedSigning.signingCertificateHistory)
            val archiveHistory = digestSignatures(archiveSigning.signingCertificateHistory)
            val exactCurrent = installedCurrent == archiveCurrent
            val forwardRotation = installedHistory.isNotEmpty() && archiveHistory.containsAll(installedHistory)
            val hasOverlap = installedCurrent.any { it in archiveHistory } ||
                archiveCurrent.any { it in installedHistory }
            exactCurrent || (forwardRotation && hasOverlap)
        } else {
            val installedDigests = digestSignatures(installedInfo.signatures)
            val archiveDigests = digestSignatures(archiveInfo.signatures)
            installedDigests.isNotEmpty() && installedDigests == archiveDigests
        }
    }

    @Suppress("DEPRECATION")
    private fun getInstalledPackageInfo(pm: PackageManager, packageName: String): PackageInfo {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
        }
    }

    @Suppress("DEPRECATION")
    private fun getArchivePackageInfo(pm: PackageManager, apkPath: String): PackageInfo? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.getPackageArchiveInfo(apkPath, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            pm.getPackageArchiveInfo(apkPath, PackageManager.GET_SIGNATURES)
        }
    }

    private fun digestSignatures(sigs: Array<Signature>?): Set<String> {
        if (sigs.isNullOrEmpty()) return emptySet()
        val md = MessageDigest.getInstance("SHA-256")
        return sigs.map { sig ->
            md.digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
        }.toSet()
    }
}
