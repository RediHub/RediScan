package com.redisense.rediscan.feature.library

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redisense.rediscan.core.data.AppUpdateStatus
import com.redisense.rediscan.core.data.YuvSupportStatus
import com.redisense.rediscan.core.ui.LocalFloatingBarBottomPadding
import com.redisense.rediscan.core.ui.RsBottomDialog
import com.redisense.rediscan.core.ui.RsCollapsingScaffold
import com.redisense.rediscan.core.ui.RsGroupedCard
import com.redisense.rediscan.core.ui.RsInsetDivider
import com.redisense.rediscan.core.ui.RsSectionHeader
import com.redisense.rediscan.core.ui.RsTokens
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle

data class AppVersionInfo(
    val versionName: String,
    val stillDetectorVersion: String,
    val liveDetectorVersion: String,
    val uiVersion: String,
)

internal fun formatVersionInfoLines(info: AppVersionInfo): List<String> = buildList {
    add("Version ${info.versionName}")
    if (info.stillDetectorVersion == info.liveDetectorVersion) {
        add("Detector Version - ${info.stillDetectorVersion}")
    } else {
        add("Still Detector - ${info.stillDetectorVersion}")
        add("Live Detector - ${info.liveDetectorVersion}")
    }
    add("UI Version - ${info.uiVersion}")
}

@Composable
fun SettingsScreen(
    onNavigateToDevices: () -> Unit,
    onNavigateToCameraCompatibility: () -> Unit,
    onNavigateToLogs: () -> Unit,
    versionInfo: AppVersionInfo? = null,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    LibraryChrome {
        SettingsScreenContent(
            onNavigateToDevices = onNavigateToDevices,
            onNavigateToCameraCompatibility = onNavigateToCameraCompatibility,
            onNavigateToLogs = onNavigateToLogs,
            versionInfo = versionInfo,
            viewModel = viewModel,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun SettingsScreenContent(
    onNavigateToDevices: () -> Unit,
    onNavigateToCameraCompatibility: () -> Unit,
    onNavigateToLogs: () -> Unit,
    versionInfo: AppVersionInfo? = null,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val activeProviderId by viewModel.activeProviderId.collectAsStateWithLifecycle()
    val quota by viewModel.quota.collectAsStateWithLifecycle()
    val accountInfo by viewModel.accountInfo.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val syncProgress by viewModel.syncProgress.collectAsStateWithLifecycle()
    val pausedUntil by viewModel.pausedUntil.collectAsStateWithLifecycle()
    val pausedReason by viewModel.pausedReason.collectAsStateWithLifecycle()
    val importDpi by viewModel.importDpi.collectAsStateWithLifecycle()
    val imageFormat by viewModel.imageFormat.collectAsStateWithLifecycle()
    val heicSupported by viewModel.heicSupported.collectAsStateWithLifecycle()
    val encodingNotice by viewModel.encodingNotice.collectAsStateWithLifecycle()
    val jpegFreeEnabled by viewModel.jpegFreeEnabled.collectAsStateWithLifecycle()
    val reviewAfterEachScan by viewModel.reviewAfterEachScan.collectAsStateWithLifecycle()
    val cameraCompatibility by viewModel.cameraCompatibility.collectAsStateWithLifecycle()
    val compatibilityTestState by viewModel.compatibilityTestState.collectAsStateWithLifecycle()
    val multiFrameMode by viewModel.multiFrameMode.collectAsStateWithLifecycle()
    val storagePath by viewModel.storagePath.collectAsStateWithLifecycle()
    val storageNotice by viewModel.storageNotice.collectAsStateWithLifecycle()
    val appUpdateState by viewModel.appUpdateState.collectAsStateWithLifecycle()
    val context = androidx.compose.ui.platform.LocalContext.current

    var showPauseDialog by remember { mutableStateOf(false) }
    var confirmUnlink by remember { mutableStateOf(false) }
    var showNextcloudConnectDialog by remember { mutableStateOf(false) }
    var pendingCertTrust by remember { mutableStateOf<com.redisense.rediscan.sync.webdav.CertTrustRequest?>(null) }

    val consentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result -> viewModel.onConsentResult(result.data) }
    val eventLifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(viewModel, eventLifecycle) {
        eventLifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.pendingConsent.collect { intentSender ->
                try {
                    consentLauncher.launch(IntentSenderRequest.Builder(intentSender).build())
                } catch (_: Exception) {
                    viewModel.onConsentResult(null)
                }
            }
        }
    }
    LaunchedEffect(viewModel, eventLifecycle) {
        eventLifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.pendingCertTrust.collect { request -> pendingCertTrust = request }
        }
    }
    LaunchedEffect(viewModel, eventLifecycle) {
        eventLifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            viewModel.refreshUpdatePermissionState()
        }
    }

    RsCollapsingScaffold(title = "Settings") {
        val floatingNavBottom = LocalFloatingBarBottomPadding.current
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(start = 4.dp, end = 4.dp, top = 8.dp, bottom = 24.dp + floatingNavBottom),
        ) {
            RsSectionHeader("Scanning & image quality")
            RsGroupedCard {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    val compatReport = compatibilityTestState.report
                    val legacyYuvActive = cameraCompatibility?.contains("trying public YUV", ignoreCase = true) == true
                    val yuvExplicitlyFailed = cameraCompatibility?.contains("using JPEG capture", ignoreCase = true) == true
                    val hasSupportedYuv = !yuvExplicitlyFailed && (
                        compatReport == null ||
                            compatReport.rows.any { it.status == YuvSupportStatus.SUPPORTED } ||
                            legacyYuvActive
                        )
                    val showFusion = android.os.Build.VERSION.SDK_INT >= 33 && jpegFreeEnabled && hasSupportedYuv
                    SettingsScanningSection(
                        imageFormat, heicSupported, jpegFreeEnabled, multiFrameMode, importDpi, encodingNotice,
                        viewModel::setImageFormat, viewModel::setJpegFreeEnabled, viewModel::setMultiFrameMode,
                        viewModel::setDpi, onNavigateToCameraCompatibility,
                        showFusion = showFusion,
                        reviewAfterEachScan = reviewAfterEachScan,
                        onReviewAfterEachScanChange = viewModel::setReviewAfterEachScan,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                RsSectionHeader("Sync & backup", modifier = Modifier.weight(1f))
                SettingsInfoButton("Sync & backup", SettingsHelp.SYNC)
            }
            RsGroupedCard {
                Column(modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 10.dp)) {
                    SettingsSyncSection(
                        activeProviderId, accountInfo, quota, status, pausedUntil,
                        viewModel::onConnectDriveClicked, { showNextcloudConnectDialog = true },
                        viewModel::onSyncNowClicked, { showPauseDialog = true }, viewModel::resumeSyncNow,
                        { confirmUnlink = true },
                        syncProgress = syncProgress,
                        pausedReason = pausedReason,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            RsSectionHeader("Storage")
            RsGroupedCard {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                    SettingsStorageSection(storagePath, storageNotice)
                }
            }
            Spacer(Modifier.height(8.dp))
            RsSectionHeader("More")
            RsGroupedCard {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                    SettingsPreferenceRow("Connected devices", "Devices in your synced library", SettingsHelp.DEVICES,
                        onClick = onNavigateToDevices) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = RsTokens.TextSecondary)
                    }
                    RsInsetDivider(startIndent = 0.dp, endIndent = 0.dp)
                    SettingsPreferenceRow("Logs", "Capture and processing details", SettingsHelp.LOGS,
                        onClick = onNavigateToLogs) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = RsTokens.TextSecondary)
                    }
                    RsInsetDivider(startIndent = 0.dp, endIndent = 0.dp)
                    val updateSummary = when (val st = appUpdateState.status) {
                        is AppUpdateStatus.Checking -> "Checking…"
                        is AppUpdateStatus.Downloading -> st.progress?.let { p ->
                            "Downloading ${st.versionName} (${(p * 100).toInt()}%)…"
                        } ?: "Downloading ${st.versionName}…"
                        is AppUpdateStatus.ReadyToInstall -> {
                            if (!appUpdateState.unknownSourcesAllowed) {
                                "${st.versionName} ready — enable app installs"
                            } else {
                                "${st.versionName} ready — tap to install"
                            }
                        }
                        is AppUpdateStatus.Installing -> "Installing ${st.versionName}…"
                        is AppUpdateStatus.UpToDate -> {
                            if (appUpdateState.unknownSourcesAllowed) "Up to date · Automatic updates on"
                            else "Up to date · Enable app installs"
                        }
                        is AppUpdateStatus.Error -> st.message
                        is AppUpdateStatus.Idle -> {
                            if (!appUpdateState.unknownSourcesAllowed) "Enable unknown-app installs for auto-updates"
                            else if (appUpdateState.canInstallSilently) "Automatic updates on"
                            else "Tap to check for updates"
                        }
                    }
                    SettingsPreferenceRow(
                        title = "App updates",
                        summary = updateSummary,
                        details = SettingsHelp.APP_UPDATES,
                        onClick = {
                            if (!appUpdateState.unknownSourcesAllowed && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                                val intent = android.content.Intent(
                                    android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    android.net.Uri.parse("package:${context.packageName}"),
                                )
                                runCatching { context.startActivity(intent) }
                            } else if (appUpdateState.status is AppUpdateStatus.ReadyToInstall) {
                                viewModel.installStagedUpdateNow()
                            } else if (appUpdateState.status !is AppUpdateStatus.Checking &&
                                appUpdateState.status !is AppUpdateStatus.Downloading &&
                                appUpdateState.status !is AppUpdateStatus.Installing
                            ) {
                                viewModel.checkForUpdates()
                            }
                        },
                    ) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = RsTokens.TextSecondary)
                    }
                }
            }
            if (versionInfo != null) {
                Spacer(Modifier.height(20.dp))
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    formatVersionInfoLines(versionInfo).forEach { line ->
                        Text(
                            text = line,
                            fontFamily = RsTokens.SecFontFamily,
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                            color = RsTokens.TextSecondary,
                        )
                    }
                }
            }
        }
    }

    if (showNextcloudConnectDialog) {
        NextcloudConnectDialog(
            onConnect = { serverUrl, username, appPassword ->
                showNextcloudConnectDialog = false
                viewModel.onConnectNextcloudClicked(serverUrl, username, appPassword)
            },
            onDismiss = { showNextcloudConnectDialog = false },
        )
    }

    pendingCertTrust?.let { request ->
        RsBottomDialog(
            title = "Untrusted certificate",
            onDismissRequest = { viewModel.onCertTrustDecision(false); pendingCertTrust = null },
            confirmLabel = "Trust",
            onConfirm = { viewModel.onCertTrustDecision(true); pendingCertTrust = null },
        ) {
            Text(
                "The certificate for ${request.host} isn't signed by a known authority.\n\nFingerprint (SHA-256):\n${request.fingerprint}",
                fontFamily = RsTokens.SecFontFamily,
                fontSize = 14.sp,
                color = RsTokens.TextSecondary,
            )
        }
    }

    if (showPauseDialog) {
        PauseSyncDialog(
            onDismiss = { showPauseDialog = false },
            onSelect = { duration -> viewModel.pauseSyncFor(duration); showPauseDialog = false },
        )
    }

    if (confirmUnlink) {
        RsBottomDialog(
            title = "Unlink account?",
            onDismissRequest = { confirmUnlink = false },
            confirmLabel = "Unlink",
            isDestructive = true,
            onConfirm = { viewModel.unlinkAccount(); confirmUnlink = false },
        ) {
            Text(
                "Sync will stop until you connect again. Your scans stay on this device.",
                fontFamily = RsTokens.SecFontFamily,
                fontSize = 14.sp,
                color = RsTokens.TextSecondary,
            )
        }
    }
}

@Composable
private fun PauseSyncDialog(onDismiss: () -> Unit, onSelect: (PauseDuration) -> Unit) {
    RsBottomDialog(
        title = "Pause sync",
        onDismissRequest = onDismiss,
        confirmLabel = "Done",
        onConfirm = onDismiss,
    ) {
        PauseDuration.entries.forEach { duration ->
            TextButton(onClick = { onSelect(duration) }, modifier = Modifier.fillMaxWidth()) {
                Text(
                    duration.label,
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Start,
                    fontFamily = RsTokens.SecFontFamily,
                    color = RsTokens.TextPrimary,
                )
            }
        }
    }
}

// Same "duplicated per-file" amber convention already used in LibraryRowItem.kt/LibraryScreen.kt/DocumentDetailScreen.kt.
private val DarkAmberColor = Color(0xFFEBA941)
private val LightAmberColor = Color(0xFFA36000)

@Composable
private fun pausedAmberColor(): Color = if (isSystemInDarkTheme()) DarkAmberColor else LightAmberColor
