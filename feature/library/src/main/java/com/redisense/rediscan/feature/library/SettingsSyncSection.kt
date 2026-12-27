package com.redisense.rediscan.feature.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.redisense.rediscan.core.data.SyncProgress
import com.redisense.rediscan.core.sync.AccountInfo
import com.redisense.rediscan.core.sync.Quota
import com.redisense.rediscan.core.ui.R as CoreUiR
import com.redisense.rediscan.sync.gdrive.GDRIVE_PROVIDER_ID
import com.redisense.rediscan.sync.webdav.NEXTCLOUD_PROVIDER_ID

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsSyncSection(
    activeProviderId: String?,
    accountInfo: AccountInfo?,
    quota: Quota?,
    status: SyncStatus,
    pausedUntil: Long?,
    onConnectDriveClick: () -> Unit,
    onConnectNextcloudClick: () -> Unit,
    onSyncNowClick: () -> Unit,
    onPauseClick: () -> Unit,
    onResumeClick: () -> Unit,
    onUnlinkClick: () -> Unit,
    syncProgress: SyncProgress? = null,
    pausedReason: String? = null,
) {
    val serviceName = when (activeProviderId) {
        GDRIVE_PROVIDER_ID -> "Google Drive"
        NEXTCLOUD_PROVIDER_ID -> "Nextcloud"
        else -> null
    }
    if (serviceName == null) {
        Column {
            Surface(
                shape = RoundedCornerShape(50),
                color = MaterialTheme.colorScheme.surfaceVariant,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Text(
                    "Not connected",
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = canvasForeground(MaterialTheme.colorScheme.onSurfaceVariant),
                )
            }
            Spacer(Modifier.height(12.dp))
            OutlinedButton(
                colors = ButtonDefaults.outlinedButtonColors(contentColor = canvasForeground(MaterialTheme.colorScheme.primary)),
                onClick = onConnectDriveClick,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Icon(painterResource(CoreUiR.drawable.ic_google_drive), contentDescription = null, tint = Color.Unspecified, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Text("Connect Google Drive")
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                colors = ButtonDefaults.outlinedButtonColors(contentColor = canvasForeground(MaterialTheme.colorScheme.primary)),
                onClick = onConnectNextcloudClick,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Icon(painterResource(CoreUiR.drawable.ic_nextcloud), contentDescription = null, tint = Color.Unspecified, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Text("Connect Nextcloud (WebDAV)")
            }
        }
        return
    }

    Column {
        val headerText: String
        val headerColor: Color
        when {
            pausedReason == "AUTH_DEAD" -> {
                headerText = "$serviceName · Sign-in expired"
                headerColor = MaterialTheme.colorScheme.error
            }
            pausedReason == "QUOTA_FULL" -> {
                headerText = "$serviceName · Storage full"
                headerColor = MaterialTheme.colorScheme.error
            }
            status is SyncStatus.Error -> {
                headerText = if (isAuthSyncError(status.message)) {
                    "$serviceName · Sign-in required"
                } else {
                    "$serviceName · Sync error"
                }
                headerColor = MaterialTheme.colorScheme.error
            }
            else -> {
                headerText = "Connected to $serviceName"
                headerColor = Color.Unspecified
            }
        }
        Text(headerText, style = MaterialTheme.typography.bodyLarge, color = headerColor)
        val accountLabel = accountInfo?.email ?: accountInfo?.displayName
        if (accountLabel != null) {
            Text(accountLabel, style = MaterialTheme.typography.bodySmall, color = canvasForeground(MaterialTheme.colorScheme.onSurfaceVariant))
        }

        val totalBytes = quota?.totalBytes
        if (quota != null && totalBytes != null && totalBytes > 0) {
            Spacer(Modifier.height(12.dp))
            LinearProgressIndicator(
                progress = { (quota.usedBytes.toFloat() / totalBytes).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "${formatSize(quota.usedBytes)} of ${formatSize(totalBytes)} used",
                style = MaterialTheme.typography.bodySmall,
                color = canvasForeground(MaterialTheme.colorScheme.onSurfaceVariant),
            )
        }

        val isSyncing = (status is SyncStatus.Syncing) || (syncProgress != null)
        val hasPausedError = pausedReason == "AUTH_DEAD" || pausedReason == "QUOTA_FULL"
        Spacer(Modifier.height(12.dp))
        Text(
            syncStatusLabel(status, isSyncing, syncProgress, pausedReason, serviceName),
            style = MaterialTheme.typography.bodySmall,
            color = when {
                hasPausedError -> MaterialTheme.colorScheme.error
                isSyncing -> MaterialTheme.colorScheme.primary
                else -> canvasForeground(MaterialTheme.colorScheme.onSurfaceVariant)
            },
        )
        if (pausedUntil != null) {
            Spacer(Modifier.height(3.dp))
            Text(
                if (pausedUntil == Long.MAX_VALUE) "Sync is paused" else "Sync paused until ${formatClockTime(pausedUntil)}",
                color = pausedAmberColor(),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (isSyncing) {
            Spacer(Modifier.height(6.dp))
            val p = syncProgress
            if (p != null && p.total > 0) {
                LinearProgressIndicator(
                    progress = { (p.done.toFloat() / p.total.toFloat()).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(2.dp),
                )
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(2.dp))
            }
        }
        Spacer(Modifier.height(4.dp))

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            if (pausedReason == "AUTH_DEAD") {
                TextButton(
                    colors = ButtonDefaults.textButtonColors(contentColor = canvasForeground(MaterialTheme.colorScheme.primary)),
                    onClick = if (activeProviderId == GDRIVE_PROVIDER_ID) onConnectDriveClick else onConnectNextcloudClick,
                    enabled = !isSyncing,
                ) { Text("Fix now") }
            } else {
                TextButton(
                    colors = ButtonDefaults.textButtonColors(contentColor = canvasForeground(MaterialTheme.colorScheme.primary)),
                    onClick = onSyncNowClick,
                    enabled = !isSyncing,
                ) { Text("Sync now") }
            }

            if (pausedUntil != null) {
                TextButton(colors = ButtonDefaults.textButtonColors(contentColor = canvasForeground(MaterialTheme.colorScheme.primary)), onClick = onResumeClick) { Text("Resume") }
            } else {
                TextButton(colors = ButtonDefaults.textButtonColors(contentColor = canvasForeground(MaterialTheme.colorScheme.primary)), onClick = onPauseClick) { Text("Pause") }
            }

            TextButton(onClick = onUnlinkClick, colors = ButtonDefaults.textButtonColors(contentColor = canvasForeground(MaterialTheme.colorScheme.error))) {
                Text("Unlink")
            }
        }
    }
}

private fun isAuthSyncError(message: String): Boolean {
    val lower = message.lowercase()
    return lower.contains("auth") ||
        lower.contains("sign-in") ||
        lower.contains("revoked") ||
        lower.contains("expired") ||
        lower.contains("unauthorized") ||
        lower.contains("401") ||
        lower.contains("403") ||
        lower.contains("credential") ||
        lower.contains("token")
}

private fun syncStatusLabel(
    status: SyncStatus,
    isSyncing: Boolean,
    syncProgress: SyncProgress?,
    pausedReason: String?,
    serviceName: String,
): String = when {
    pausedReason == "AUTH_DEAD" -> "Sign-in expired — tap Fix now to reconnect"
    pausedReason == "QUOTA_FULL" -> "$serviceName storage is full"
    isSyncing -> syncProgress?.let { p ->
        if (p.total > 0) "${p.phase} ${p.done} of ${p.total}…" else "${p.phase}…"
    } ?: "Syncing…"
    status is SyncStatus.Done -> "Synced"
    status is SyncStatus.Error -> "Sync failed: ${status.message}"
    status is SyncStatus.Connecting -> "Connecting…"
    else -> "Connected"
}

private val DarkAmberColor = androidx.compose.ui.graphics.Color(0xFFEBA941)
private val LightAmberColor = androidx.compose.ui.graphics.Color(0xFFA36000)

@Composable
private fun pausedAmberColor(): androidx.compose.ui.graphics.Color =
    DarkAmberColor
