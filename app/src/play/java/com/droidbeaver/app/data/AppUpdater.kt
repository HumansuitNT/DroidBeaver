package com.droidbeaver.app.data

import android.content.Context
import com.droidbeaver.app.model.AppUpdateInfo

/**
 * Play Store flavor stub: self-updating via APK sideloading is disabled.
 */
object AppUpdater {
    const val REPO_OWNER = "HumansuitNT"
    const val REPO_NAME = "DroidBeaver"
    val CURRENT_VERSION: String
        get() = com.droidbeaver.app.BuildConfig.VERSION_NAME
    const val isSelfUpdateSupported = false

    fun getInstalledVersionName(context: Context): String {
        return runCatching {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: CURRENT_VERSION
        }.getOrDefault(CURRENT_VERSION)
    }

    fun canRequestPackageInstalls(context: Context): Boolean = false

    fun openUnknownAppSourcesSettings(context: Context) {
        // No-op in Play Store flavor
    }

    suspend fun checkForUpdate(
        context: Context? = null,
        lastKnownTag: String = ""
    ): Result<AppUpdateInfo?> = Result.success(null)

    suspend fun downloadAndInstallApk(
        context: Context,
        downloadUrl: String,
        sha256DownloadUrl: String? = null,
        onProgress: (Int) -> Unit
    ): Result<Unit> = Result.failure(
        UnsupportedOperationException("Обновления в этой сборке управляются через Google Play.")
    )
}
