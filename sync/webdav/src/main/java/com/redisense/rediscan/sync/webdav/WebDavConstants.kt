package com.redisense.rediscan.sync.webdav

/** [com.redisense.rediscan.core.sync.SyncProvider.id] value, and the `provider` key used in `RemoteIndex`/`UploadSession` rows. */
const val NEXTCLOUD_PROVIDER_ID = "nextcloud"

/** Fixed root folder name under the user's Nextcloud files root — same name as Drive's, SPEC §3's "one layout, one code path". */
const val WEBDAV_ROOT_FOLDER_NAME = "RediScanApp"
