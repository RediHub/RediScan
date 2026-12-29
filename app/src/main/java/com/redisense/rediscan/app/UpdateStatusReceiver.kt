package com.redisense.rediscan.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.util.Log
import androidx.core.content.IntentCompat
import com.redisense.rediscan.core.data.ProgressNotifications
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

class UpdateStatusReceiver : BroadcastReceiver() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface UpdateStatusEntryPoint {
        fun appUpdateManager(): AppUpdateManager
    }

    companion object {
        private const val TAG = "UpdateStatusReceiver"
        const val EXTRA_VERSION_NAME = "extra_version_name"
        const val EXTRA_SESSION_ID = "extra_session_id"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val statusMessage = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        val sessionId = intent.getIntExtra(
            PackageInstaller.EXTRA_SESSION_ID,
            intent.getIntExtra(EXTRA_SESSION_ID, -1),
        )
        val versionName = intent.getStringExtra(EXTRA_VERSION_NAME) ?: "New version"
        val manager = runCatching {
            EntryPointAccessors.fromApplication(context.applicationContext, UpdateStatusEntryPoint::class.java)
                .appUpdateManager()
        }.getOrNull()

        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirmIntent = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                if (confirmIntent != null) {
                    confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    val launchedDirectly = if (manager?.isAppInForeground == true) {
                        runCatching { context.startActivity(confirmIntent) }.isSuccess
                    } else {
                        false
                    }
                    if (launchedDirectly) {
                        ProgressNotifications.cancelAppUpdate(context)
                        Log.i(TAG, "Launched user-action confirm dialog directly for $versionName (session=$sessionId)")
                    } else {
                        manager?.onPendingUserAction(versionName)
                        val pendingIntent = PendingIntent.getActivity(
                            context,
                            ProgressNotifications.APP_UPDATE_NOTIFICATION_ID,
                            confirmIntent,
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                        )
                        ProgressNotifications.notifyAppUpdateReady(context, versionName, pendingIntent)
                        Log.i(TAG, "Posted user-action notification for $versionName (session=$sessionId)")
                    }
                } else {
                    Log.w(TAG, "STATUS_PENDING_USER_ACTION missing EXTRA_INTENT (session=$sessionId)")
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                Log.i(TAG, "Update succeeded (session=$sessionId, version=$versionName)")
                if (manager != null) {
                    manager.onInstallSuccess()
                } else {
                    AppUpdateManager.clearPersistedStagedState(context)
                    AppUpdateManager.cleanupUpdateCacheFiles(context)
                    ProgressNotifications.cancelAppUpdate(context)
                }
            }
            else -> {
                Log.w(TAG, "Update failed: status=$status session=$sessionId message=$statusMessage")
                if (manager != null) {
                    manager.onInstallFailure(sessionId, status, statusMessage)
                } else {
                    AppUpdateManager.clearPersistedStagedState(context)
                    AppUpdateManager.cleanupUpdateCacheFiles(context)
                    ProgressNotifications.cancelAppUpdate(context)
                }
            }
        }
    }
}
