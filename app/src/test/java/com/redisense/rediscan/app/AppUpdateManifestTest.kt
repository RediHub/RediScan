package com.redisense.rediscan.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateManifestTest {
    private val validSha = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

    private fun manifestJson(
        versionCode: Int = 214,
        versionName: String = "V5.3-R214",
        apkUrl: String = "https://github.com/RediHub/rediscan-releases/releases/download/v214/RediScan-V5.3-R214.apk",
        sha256: String = validSha,
        minSdk: Int = 26,
    ): String = """
        {
          "versionCode": $versionCode,
          "versionName": "$versionName",
          "apkUrl": "$apkUrl",
          "sha256": "$sha256",
          "minSdk": $minSdk,
          "extraFieldIgnored": true
        }
    """.trimIndent()

    @Test
    fun `valid newer manifest with unknown extra field is accepted`() {
        val result = parseAndValidateManifest(manifestJson(), currentVersionCode = 213, sdkInt = 35)
        assertTrue(result is ManifestValidationResult.UpdateAvailable)
        val manifest = (result as ManifestValidationResult.UpdateAvailable).manifest
        assertEquals(214, manifest.versionCode)
        assertEquals("V5.3-R214", manifest.versionName)
    }

    @Test
    fun `non-https manifest url is rejected`() {
        val result = parseAndValidateManifest(
            rawJson = manifestJson(),
            currentVersionCode = 213,
            sdkInt = 35,
            manifestUrl = "http://github.com/RediHub/rediscan-releases/releases/latest/download/manifest.json",
        )
        assertTrue(result is ManifestValidationResult.Rejected)
    }

    @Test
    fun `non-https apk url is rejected`() {
        val result = parseAndValidateManifest(
            rawJson = manifestJson(apkUrl = "http://example.com/app.apk"),
            currentVersionCode = 213,
            sdkInt = 35,
        )
        assertTrue(result is ManifestValidationResult.Rejected)
    }

    @Test
    fun `equal or older versionCode returns UpToDate`() {
        assertEquals(
            ManifestValidationResult.UpToDate,
            parseAndValidateManifest(manifestJson(versionCode = 213), currentVersionCode = 213, sdkInt = 35),
        )
        assertEquals(
            ManifestValidationResult.UpToDate,
            parseAndValidateManifest(manifestJson(versionCode = 212), currentVersionCode = 213, sdkInt = 35),
        )
    }

    @Test
    fun `device below minSdk is rejected`() {
        val result = parseAndValidateManifest(
            rawJson = manifestJson(minSdk = 31),
            currentVersionCode = 213,
            sdkInt = 30,
        )
        assertTrue(result is ManifestValidationResult.Rejected)
    }

    @Test
    fun `invalid sha256 in manifest is rejected`() {
        val result = parseAndValidateManifest(
            rawJson = manifestJson(sha256 = "not-a-hash"),
            currentVersionCode = 213,
            sdkInt = 35,
        )
        assertTrue(result is ManifestValidationResult.Rejected)
    }

    @Test
    fun `sha256 comparison is case-insensitive`() {
        assertTrue(isSha256Match(validSha.uppercase(), validSha.lowercase()))
        assertFalse(isSha256Match("a".repeat(64), validSha))
        assertFalse(isSha256Match(validSha, "short"))
    }

    @Test
    fun `idle gate allows commit only when completely idle and throttled interval passed`() {
        val idle = UpdateIdleSnapshot(
            appInForeground = false,
            backgroundedDurationMs = 35_000L,
            cameraActive = false,
            syncRunning = false,
            importIncomplete = false,
            pageProcessingActive = false,
            imageImportPreparing = false,
            ocrActive = false,
            msSinceLastCommitAttempt = 90_000L,
        )
        assertTrue(canCommitSilently(idle))
        assertTrue(canCommitSilently(idle.copy(msSinceLastCommitAttempt = null)))

        assertFalse(canCommitSilently(idle.copy(appInForeground = true)))
        assertFalse(canCommitSilently(idle.copy(backgroundedDurationMs = 29_999L)))
        assertFalse(canCommitSilently(idle.copy(cameraActive = true)))
        assertFalse(canCommitSilently(idle.copy(syncRunning = true)))
        assertFalse(canCommitSilently(idle.copy(importIncomplete = true)))
        assertFalse(canCommitSilently(idle.copy(pageProcessingActive = true)))
        assertFalse(canCommitSilently(idle.copy(imageImportPreparing = true)))
        assertFalse(canCommitSilently(idle.copy(ocrActive = true)))
        assertFalse(canCommitSilently(idle.copy(msSinceLastCommitAttempt = 59_999L)))
    }
}
