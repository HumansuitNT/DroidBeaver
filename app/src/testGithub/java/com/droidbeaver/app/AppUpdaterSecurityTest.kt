package com.droidbeaver.app

import com.droidbeaver.app.data.AppUpdater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AppUpdaterSecurityTest {

    @Test
    fun validateDownloadUrlAllowsOnlyTrustedHttpsGithubHosts() {
        val allowed = listOf(
            "https://github.com/HumansuitNT/DroidBeaver/releases/download/v6.0.0/DroidBeaver-v6.0.0.apk",
            "https://objects.githubusercontent.com/github-production-release-asset-123/file.apk",
            "https://release-assets.githubusercontent.com/github-production-release-asset-456/file.apk.sha256"
        )
        allowed.forEach { raw ->
            val url = AppUpdater.validateDownloadUrl(raw)
            assertEquals("https", url.protocol)
        }

        val blocked = listOf(
            "http://github.com/HumansuitNT/DroidBeaver/releases/download/v6.0.0/DroidBeaver.apk",
            "https://evil.example.com/DroidBeaver.apk",
            "https://github.com.evil.com/DroidBeaver.apk",
            "https://api.github.com/repos/HumansuitNT/DroidBeaver/releases/latest",
            "https://user:pass@github.com/HumansuitNT/DroidBeaver/releases/download/v6.0.0/DroidBeaver.apk",
            "https://github.com:8443/HumansuitNT/DroidBeaver/releases/download/v6.0.0/DroidBeaver.apk",
            "https://github.com/otherowner/otherrepo/releases/download/v6.0.0/DroidBeaver.apk",
            "https://github.com/HumansuitNT/DroidBeaver/releases/download/../archive/main.zip",
            "file:///etc/passwd"
        )
        blocked.forEach { raw ->
            try {
                AppUpdater.validateDownloadUrl(raw)
                fail("Expected untrusted URL to be rejected: $raw")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun redirectTagRegexRejectsTraversalAndSpecialChars() {
        val field = AppUpdater::class.java.getDeclaredField("VALID_TAG_REGEX").apply {
            isAccessible = true
        }
        val tagRegex = field.get(AppUpdater) as Regex

        assertTrue(tagRegex.matches("v6.0.1"))
        assertTrue(tagRegex.matches("v6.0.0-build.16"))
        assertTrue(tagRegex.matches("release_2026.1"))

        assertFalse(tagRegex.matches("../../evil"))
        assertFalse(tagRegex.matches("v6.0.0/extra"))
        assertFalse(tagRegex.matches("v6.0.0?foo=bar"))
        assertFalse(tagRegex.matches("v6.0.0#frag"))
        assertFalse(tagRegex.matches("v6.0.0;rm"))
    }

    @Test
    fun isNewerReleasePreventsDowngradesAndComparesBuilds() {
        assertTrue(AppUpdater.isNewerRelease("v6.1.0", "6.0.0", "", ""))
        assertTrue(AppUpdater.isNewerRelease("v6.0.0-build.16", "6.0.0-build.15", "", ""))
        assertTrue(AppUpdater.isNewerRelease("v6.0.0-build.1", "6.0.0", "", ""))

        assertFalse(AppUpdater.isNewerRelease("v6.0.0", "6.0.0", "", ""))
        assertFalse(AppUpdater.isNewerRelease("v5.9.9", "6.0.0", "", ""))
        assertFalse(AppUpdater.isNewerRelease("v6.0.0-build.14", "6.0.0-build.15", "", ""))
    }
}
