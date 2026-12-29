package com.redisense.rediscan.core.data

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import java.util.concurrent.ConcurrentHashMap

/**
 * Shared progress-notification plumbing for background work (Import, OCR backfill, capture
 * processing) — one channel, one builder shape, three call sites. `NotificationManagerCompat`
 * (androidx.core 1.19) already no-ops safely on API 33+ if the user denied `POST_NOTIFICATIONS` —
 * no permission check needed at each call site.
 */
object ProgressNotifications {
    const val CHANNEL_ID = "rediscan_progress"
    const val UPDATES_ALERT_CHANNEL_ID = "rediscan_updates_alert"
    const val IMPORT_NOTIFICATION_ID = 1001
    const val OCR_NOTIFICATION_ID = 1002
    const val CAPTURE_NOTIFICATION_ID = 1003
    const val SYNC_NOTIFICATION_ID = 1004
    const val IMAGE_IMPORT_READY_NOTIFICATION_ID = 1005
    const val IMAGE_IMPORT_PREPARING_NOTIFICATION_ID = 1006
    const val APP_UPDATE_NOTIFICATION_ID = 1007
    const val APP_UPDATED_NOTIFICATION_ID = 1008
    const val APP_UPDATE_DOWNLOADING_NOTIFICATION_ID = 1009
    const val ACTION_REVIEW_PREPARED_IMPORT = "com.redisense.rediscan.ACTION_REVIEW_PREPARED_IMPORT"
    const val EXTRA_IMPORT_SESSION_ID = "extra_import_session_id"

    // Throttle: without this, a caller reporting per-page progress (e.g. a 400-page import)
    // rebuilds+reposts a Notification on every single page, which visibly flickers/jitters in
    // the shade — `setOnlyAlertOnce` only suppresses sound/vibration, not the visual re-render.
    private val lastPostAtMs = ConcurrentHashMap<Int, Long>()
    private val activeNotificationIds = ConcurrentHashMap.newKeySet<Int>()
    private const val MIN_INTERVAL_MS = 400L

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(CHANNEL_ID, "Background progress", NotificationManager.IMPORTANCE_LOW)
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    fun ensureUpdateAlertChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(UPDATES_ALERT_CHANNEL_ID, "App updates", NotificationManager.IMPORTANCE_HIGH)
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    /** [total] <= 0 means "unknown total" — shows an indeterminate bar instead of a fraction. */
    @SuppressLint("MissingPermission") // see class doc — NotificationManagerCompat no-ops safely if POST_NOTIFICATIONS was denied
    fun notifyProgress(
        context: Context,
        notificationId: Int,
        title: String,
        current: Int,
        total: Int,
        contentIntent: PendingIntent? = null,
    ) {
        val now = System.currentTimeMillis()
        val isFinal = total > 0 && current >= total
        if (!isFinal && now - (lastPostAtMs[notificationId] ?: 0L) < MIN_INTERVAL_MS) return
        lastPostAtMs[notificationId] = now

        val indeterminate = total <= 0
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(if (indeterminate) "$current done" else "$current of $total")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(if (indeterminate) 0 else total, current, indeterminate)
            .apply { if (contentIntent != null) setContentIntent(contentIntent) }
            .build()
        activeNotificationIds.add(notificationId)
        NotificationManagerCompat.from(context).notify(notificationId, notification)
    }

    fun buildImportForegroundNotification(
        context: Context,
        current: Int,
        total: Int,
    ): Notification {
        ensureChannel(context)
        val launchIntent = Intent().apply {
            setClassName(context.packageName, "com.redisense.rediscan.app.MainActivity")
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            IMPORT_NOTIFICATION_ID,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val indeterminate = total <= 0
        val text = if (indeterminate) {
            if (current > 0) "$current done" else "Preparing import…"
        } else {
            "$current of $total pages"
        }
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle("Importing pages")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(pendingIntent)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setProgress(if (indeterminate) 0 else total, current.coerceAtLeast(0), indeterminate)
            .build()
    }

    @SuppressLint("MissingPermission")
    fun notifyImportProgress(
        context: Context,
        current: Int,
        total: Int,
        force: Boolean = false,
    ) {
        val now = System.currentTimeMillis()
        val isFinal = total > 0 && current >= total
        if (!force && !isFinal && now - (lastPostAtMs[IMPORT_NOTIFICATION_ID] ?: 0L) < MIN_INTERVAL_MS) return
        lastPostAtMs[IMPORT_NOTIFICATION_ID] = now
        activeNotificationIds.add(IMPORT_NOTIFICATION_ID)
        NotificationManagerCompat.from(context).notify(
            IMPORT_NOTIFICATION_ID,
            buildImportForegroundNotification(context, current, total),
        )
    }

    fun buildSyncForegroundNotification(
        context: Context,
        phase: String,
        done: Int,
        total: Int,
    ): Notification {
        ensureChannel(context)
        val launchIntent = Intent().apply {
            setClassName(context.packageName, "com.redisense.rediscan.app.MainActivity")
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            SYNC_NOTIFICATION_ID,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val indeterminate = total <= 0
        val text = when {
            !indeterminate -> "$phase · $done of $total"
            done > 0 -> "$phase · $done done"
            else -> phase
        }
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle("Syncing")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(if (indeterminate) 0 else total, done, indeterminate)
            .setContentIntent(pendingIntent)
            .build()
    }

    @SuppressLint("MissingPermission")
    fun notifySyncProgress(
        context: Context,
        phase: String,
        done: Int,
        total: Int,
    ) {
        val now = System.currentTimeMillis()
        val isFinal = total > 0 && done >= total
        if (!isFinal && now - (lastPostAtMs[SYNC_NOTIFICATION_ID] ?: 0L) < MIN_INTERVAL_MS) return
        lastPostAtMs[SYNC_NOTIFICATION_ID] = now
        activeNotificationIds.add(SYNC_NOTIFICATION_ID)
        NotificationManagerCompat.from(context).notify(
            SYNC_NOTIFICATION_ID,
            buildSyncForegroundNotification(context, phase, done, total),
        )
    }

    fun cancel(context: Context, notificationId: Int) {
        lastPostAtMs.remove(notificationId) // so the next run's first post isn't wrongly throttled by a stale timestamp
        if (activeNotificationIds.remove(notificationId)) {
            NotificationManagerCompat.from(context).cancel(notificationId)
        }
    }

    @SuppressLint("MissingPermission")
    fun notifyImportReadyForReview(context: Context, sessionId: String, count: Int) {
        ensureChannel(context)
        val launchIntent = Intent(ACTION_REVIEW_PREPARED_IMPORT).apply {
            setClassName(context.packageName, "com.redisense.rediscan.app.MainActivity")
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_IMPORT_SESSION_ID, sessionId)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            IMAGE_IMPORT_READY_NOTIFICATION_ID,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val text = if (count == 1) {
            "1 image prepared. Tap to review and save."
        } else {
            "$count images prepared. Tap to review and save."
        }
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle("Import ready for review")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()
        activeNotificationIds.add(IMAGE_IMPORT_READY_NOTIFICATION_ID)
        NotificationManagerCompat.from(context).notify(IMAGE_IMPORT_READY_NOTIFICATION_ID, notification)
    }

    fun cancelImportReadyForReview(context: Context) {
        cancel(context, IMAGE_IMPORT_READY_NOTIFICATION_ID)
    }

    fun notifyImportPreparing(context: Context, current: Int, total: Int) {
        ensureChannel(context)
        val launchIntent = Intent().apply {
            setClassName(context.packageName, "com.redisense.rediscan.app.MainActivity")
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            IMAGE_IMPORT_PREPARING_NOTIFICATION_ID,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        notifyProgress(
            context = context,
            notificationId = IMAGE_IMPORT_PREPARING_NOTIFICATION_ID,
            title = "Preparing images",
            current = current,
            total = total,
            contentIntent = pendingIntent,
        )
    }

    fun cancelImportPreparing(context: Context) {
        cancel(context, IMAGE_IMPORT_PREPARING_NOTIFICATION_ID)
    }

    @SuppressLint("MissingPermission")
    fun notifyAppUpdateReady(context: Context, versionName: String, confirmIntent: PendingIntent) {
        ensureChannel(context)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle("RediScan update ready")
            .setContentText("$versionName — tap to install")
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(confirmIntent)
            .build()
        activeNotificationIds.add(APP_UPDATE_NOTIFICATION_ID)
        NotificationManagerCompat.from(context).notify(APP_UPDATE_NOTIFICATION_ID, notification)
    }

    @SuppressLint("MissingPermission")
    fun notifyAppUpdatePermissionNeeded(context: Context, versionName: String) {
        ensureChannel(context)
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                data = android.net.Uri.parse("package:${context.packageName}")
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
        } else {
            Intent().apply {
                setClassName(context.packageName, "com.redisense.rediscan.app.MainActivity")
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            APP_UPDATE_NOTIFICATION_ID,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle("RediScan update ready")
            .setContentText("$versionName — allow app installs to update")
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(pendingIntent)
            .build()
        activeNotificationIds.add(APP_UPDATE_NOTIFICATION_ID)
        NotificationManagerCompat.from(context).notify(APP_UPDATE_NOTIFICATION_ID, notification)
    }

    fun cancelAppUpdate(context: Context) {
        cancel(context, APP_UPDATE_NOTIFICATION_ID)
    }

    @SuppressLint("MissingPermission")
    fun notifyAppUpdateDownloading(context: Context, versionName: String, progress: Float?) {
        ensureChannel(context)
        val now = System.currentTimeMillis()
        val isFinal = progress != null && progress >= 1f
        if (!isFinal && now - (lastPostAtMs[APP_UPDATE_DOWNLOADING_NOTIFICATION_ID] ?: 0L) < MIN_INTERVAL_MS) {
            return
        }
        lastPostAtMs[APP_UPDATE_DOWNLOADING_NOTIFICATION_ID] = now

        val launchIntent = Intent().apply {
            setClassName(context.packageName, "com.redisense.rediscan.app.MainActivity")
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            APP_UPDATE_DOWNLOADING_NOTIFICATION_ID,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val indeterminate = progress == null
        val pct = progress?.let { (it * 100f).toInt().coerceIn(0, 100) } ?: 0
        val text = when {
            indeterminate -> "Downloading $versionName…"
            pct >= 100 -> "Preparing $versionName…"
            else -> "$versionName · $pct%"
        }
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle("Downloading RediScan update")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(if (indeterminate) 0 else 100, pct, indeterminate)
            .setContentIntent(pendingIntent)
            .build()
        activeNotificationIds.add(APP_UPDATE_DOWNLOADING_NOTIFICATION_ID)
        NotificationManagerCompat.from(context).notify(APP_UPDATE_DOWNLOADING_NOTIFICATION_ID, notification)
    }

    fun cancelAppUpdateDownloading(context: Context) {
        cancel(context, APP_UPDATE_DOWNLOADING_NOTIFICATION_ID)
    }

    @SuppressLint("MissingPermission")
    fun notifyAppUpdated(context: Context, versionName: String, headsUpReopen: Boolean = false) {
        if (headsUpReopen) {
            ensureUpdateAlertChannel(context)
        } else {
            ensureChannel(context)
        }
        val launchIntent = Intent().apply {
            setClassName(context.packageName, "com.redisense.rediscan.app.MainActivity")
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            APP_UPDATED_NOTIFICATION_ID,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = if (headsUpReopen) {
            NotificationCompat.Builder(context, UPDATES_ALERT_CHANNEL_ID)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setContentText("Updated to $versionName — tap to reopen")
        } else {
            NotificationCompat.Builder(context, CHANNEL_ID)
                .setContentText("Updated to $versionName")
        }
        val notification = builder
            .setContentTitle("RediScan updated")
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(pendingIntent)
            .build()
        activeNotificationIds.add(APP_UPDATED_NOTIFICATION_ID)
        NotificationManagerCompat.from(context).notify(APP_UPDATED_NOTIFICATION_ID, notification)
    }

    fun cancelAppUpdated(context: Context) {
        cancel(context, APP_UPDATED_NOTIFICATION_ID)
    }
}
