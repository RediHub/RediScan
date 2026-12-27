package com.redisense.rediscan.sync.gdrive

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

const val FOLDER_MIME_TYPE = "application/vnd.google-apps.folder"

val driveJson: Json = Json { ignoreUnknownKeys = true }

@Serializable
data class DriveFile(
    val id: String? = null,
    val name: String? = null,
    val parents: List<String>? = null,
    val createdTime: String? = null,
    val trashed: Boolean? = null,
    val mimeType: String? = null,
)

@Serializable
data class DriveFileList(val files: List<DriveFile> = emptyList(), val nextPageToken: String? = null)

@Serializable
data class DriveChange(val fileId: String, val removed: Boolean = false, val file: DriveFile? = null)

@Serializable
data class DriveChangeList(
    val changes: List<DriveChange> = emptyList(),
    val nextPageToken: String? = null,
    val newStartPageToken: String? = null,
)

@Serializable
data class DriveStartPageToken(val startPageToken: String)

@Serializable
data class DriveErrorDetail(val reason: String? = null, val message: String? = null)

@Serializable
data class DriveErrorBody(val error: DriveErrorInner? = null)

@Serializable
data class DriveErrorInner(
    val code: Int? = null,
    @SerialName("message") val message: String? = null,
    val errors: List<DriveErrorDetail> = emptyList(),
)

/** Best-effort — a non-JSON or unexpected error body must never crash the caller, just yields no reason. */
fun parseDriveErrorReason(body: String?): String? {
    if (body.isNullOrBlank()) return null
    return runCatching { driveJson.decodeFromString(DriveErrorBody.serializer(), body).error?.errors?.firstOrNull()?.reason }.getOrNull()
}

@Serializable
data class DriveCreateFileRequest(val name: String, val mimeType: String? = null, val parents: List<String>? = null)

@Serializable
// No default value on purpose — driveJson's Json{} uses kotlinx.serialization's default
// encodeDefaults=false, which drops any field whose value equals its declared default. Every
// call site here happens to construct this with trashed=true, so a `= true` default silently
// produced `{}` as the PATCH body forever: Drive's API treats an empty update as "no changes,"
// returns 200, and the file never actually gets trashed. Confirmed live — a readback right after
// the "successful" PATCH still showed trashed=false. This is why NOTHING in this app's history
// (delete, purge, dedup-loser cleanup, soft-delete-to-trash) ever actually trashed anything on
// Drive, despite every caller correctly believing it had succeeded.
data class DriveTrashRequest(val trashed: Boolean)

@Serializable
data class DriveRenameRequest(val name: String)

@Serializable
data class DriveAbout(val storageQuota: DriveStorageQuota? = null, val user: DriveUser? = null)

@Serializable
data class DriveStorageQuota(val usage: String? = null, val limit: String? = null)

@Serializable
data class DriveUser(val displayName: String? = null, val emailAddress: String? = null)

object DriveApiUrls {
    const val FILES = "https://www.googleapis.com/drive/v3/files"
    const val UPLOAD_FILES = "https://www.googleapis.com/upload/drive/v3/files"
    const val CHANGES = "https://www.googleapis.com/drive/v3/changes"
    const val CHANGES_START_TOKEN = "https://www.googleapis.com/drive/v3/changes/startPageToken"
    const val ABOUT = "https://www.googleapis.com/drive/v3/about"
}
