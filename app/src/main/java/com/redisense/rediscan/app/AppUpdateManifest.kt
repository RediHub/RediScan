package com.redisense.rediscan.app

import java.net.URI
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

const val UPDATE_MANIFEST_URL =
    "https://github.com/RediHub/rediscan-releases/releases/latest/download/manifest.json"

@Serializable
data class AppUpdateManifest(
    val versionCode: Int,
    val versionName: String,
    val apkUrl: String,
    val sha256: String,
    val minSdk: Int = 26,
)

sealed interface ManifestValidationResult {
    data class UpdateAvailable(val manifest: AppUpdateManifest) : ManifestValidationResult
    data object UpToDate : ManifestValidationResult
    data class Rejected(val reason: String) : ManifestValidationResult
}

data class UpdateIdleSnapshot(
    val appInForeground: Boolean,
    val backgroundedDurationMs: Long,
    val cameraActive: Boolean,
    val syncRunning: Boolean,
    val importIncomplete: Boolean,
    val pageProcessingActive: Boolean,
    val imageImportPreparing: Boolean,
    val ocrActive: Boolean,
    val msSinceLastCommitAttempt: Long?,
)

private val updateJson = Json { ignoreUnknownKeys = true }
private val SHA256_REGEX = Regex("^[0-9a-fA-F]{64}$")

internal const val MIN_BACKGROUND_IDLE_MS = 30_000L
internal const val COMMIT_THROTTLE_MS = 60_000L

internal fun isHttpsUrl(url: String): Boolean = runCatching {
    val uri = URI(url.trim())
    uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank()
}.getOrDefault(false)

internal fun isSha256Match(actualHex: String, expectedHex: String): Boolean {
    val expected = expectedHex.trim()
    if (!SHA256_REGEX.matches(expected)) return false
    return actualHex.trim().equals(expected, ignoreCase = true)
}

internal fun parseAndValidateManifest(
    rawJson: String,
    currentVersionCode: Long,
    sdkInt: Int,
    manifestUrl: String = UPDATE_MANIFEST_URL,
): ManifestValidationResult {
    if (!isHttpsUrl(manifestUrl)) {
        return ManifestValidationResult.Rejected("Manifest URL must use https://")
    }
    val manifest = runCatching {
        updateJson.decodeFromString(AppUpdateManifest.serializer(), rawJson)
    }.getOrElse { error ->
        return ManifestValidationResult.Rejected("Invalid manifest JSON: ${error.message ?: "parse error"}")
    }
    if (!isHttpsUrl(manifest.apkUrl)) {
        return ManifestValidationResult.Rejected("APK URL must use https://")
    }
    if (manifest.versionName.isBlank()) {
        return ManifestValidationResult.Rejected("Manifest versionName is blank")
    }
    if (!SHA256_REGEX.matches(manifest.sha256.trim())) {
        return ManifestValidationResult.Rejected("Manifest sha256 must be 64 hex characters")
    }
    if (manifest.versionCode.toLong() <= currentVersionCode) {
        return ManifestValidationResult.UpToDate
    }
    if (sdkInt < manifest.minSdk) {
        return ManifestValidationResult.Rejected("Requires Android API ${manifest.minSdk} (device is API $sdkInt)")
    }
    return ManifestValidationResult.UpdateAvailable(manifest)
}

internal fun canCommitSilently(snapshot: UpdateIdleSnapshot): Boolean {
    if (snapshot.appInForeground) return false
    if (snapshot.backgroundedDurationMs < MIN_BACKGROUND_IDLE_MS) return false
    if (snapshot.cameraActive) return false
    if (snapshot.syncRunning) return false
    if (snapshot.importIncomplete) return false
    if (snapshot.pageProcessingActive) return false
    if (snapshot.imageImportPreparing) return false
    if (snapshot.ocrActive) return false
    val sinceLast = snapshot.msSinceLastCommitAttempt
    if (sinceLast != null && sinceLast in 0 until COMMIT_THROTTLE_MS) return false
    return true
}
