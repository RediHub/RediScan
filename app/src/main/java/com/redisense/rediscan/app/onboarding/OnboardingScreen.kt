package com.redisense.rediscan.app.onboarding

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.core.content.ContextCompat
import com.redisense.rediscan.core.ui.RsBottomDialog
import com.redisense.rediscan.core.ui.RsGroupedCard
import com.redisense.rediscan.core.ui.RsInsetDivider
import com.redisense.rediscan.core.ui.RsSineInOut80
import com.redisense.rediscan.core.ui.RsTokens
import com.redisense.rediscan.core.ui.R as CoreUiR
import com.redisense.rediscan.core.ui.rsPressScale
import com.redisense.rediscan.feature.library.NextcloudConnectDialog
import com.redisense.rediscan.feature.library.SyncViewModel

/**
 * design-doc "sec-onboarding" implemented for this app's real architecture: no SAF folder browser
 * exists (see SafRootRepository's kdoc — SAF tree-grants were unreliable on the real target
 * device) — step 1 shows the fixed storage path as a plain label, not a folder picker. Steps 2/3
 * reuse SyncViewModel's connect flow and LocalImportScanner exactly as elsewhere in the app.
 *
 * Layout mirrors the design's own flex structure per step: steps 1/2 anchor title+content to the
 * top and pin their call-to-action to the bottom (the design's `margin-top:auto` grouping); step
 * 3 is a single vertically-centered block, matching the design file exactly.
 */
@Composable
fun OnboardingScreen(onFinished: () -> Unit, viewModel: OnboardingViewModel = hiltViewModel()) {
    val step by viewModel.step.collectAsStateWithLifecycle()

    LaunchedEffect(viewModel) {
        viewModel.finished.collect { onFinished() }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = RsTokens.OledBlack,
        contentColor = RsTokens.TextPrimary,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            OnboardingStepIndicator(
                currentStep = step,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 18.dp, bottom = 6.dp),
            )
            AnimatedContent(
                targetState = step,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                transitionSpec = {
                    val dir = if (targetState.ordinal >= initialState.ordinal) 1 else -1
                    (slideInHorizontally(tween(280, easing = RsSineInOut80)) { w -> dir * (w / 4) } +
                        fadeIn(tween(240, easing = RsSineInOut80))) togetherWith
                        (slideOutHorizontally(tween(240, easing = RsSineInOut80)) { w -> -dir * (w / 4) } +
                            fadeOut(tween(180, easing = RsSineInOut80)))
                },
                label = "onboardingStepTransition",
            ) { current ->
                when (current) {
                    OnboardingStep.CONNECT -> ConnectStep(viewModel)
                    OnboardingStep.IMPORT -> ImportStep(viewModel)
                    OnboardingStep.CAMERA_COMPATIBILITY -> CameraCompatibilityStep(viewModel)
                }
            }
        }
    }
}

@Composable
private fun OnboardingStepIndicator(currentStep: OnboardingStep, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OnboardingStep.entries.forEach { entry ->
            val active = entry == currentStep
            val width by animateDpAsState(
                targetValue = if (active) 20.dp else 6.dp,
                animationSpec = tween(220, easing = RsSineInOut80),
                label = "stepDotWidth",
            )
            val color by animateColorAsState(
                targetValue = if (active) RsTokens.PrimaryBlue else RsTokens.Divider,
                animationSpec = tween(220, easing = RsSineInOut80),
                label = "stepDotColor",
            )
            Box(
                modifier = Modifier
                    .height(6.dp)
                    .width(width)
                    .clip(CircleShape)
                    .background(color),
            )
        }
    }
}

@Composable
private fun StepColumn(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        content = content,
    )
}

@Composable
private fun StepTitle(title: String, subtitle: String) {
    Text(
        text = title,
        fontFamily = RsTokens.SecFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 28.sp,
        lineHeight = 34.sp,
        color = RsTokens.TextPrimary,
        textAlign = TextAlign.Center,
    )
    Spacer(Modifier.height(12.dp))
    Text(
        text = subtitle,
        fontFamily = RsTokens.SecFontFamily,
        fontSize = 15.sp,
        lineHeight = 22.sp,
        color = RsTokens.TextSecondary,
        textAlign = TextAlign.Center,
    )
}

@Composable
private fun PillButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val interactionSource = remember { MutableInteractionSource() }
    Button(
        onClick = onClick,
        interactionSource = interactionSource,
        modifier = modifier.fillMaxWidth().rsPressScale(interactionSource),
        shape = CircleShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = RsTokens.PrimaryBlue,
            contentColor = RsTokens.TextPrimary,
        ),
        contentPadding = PaddingValues(vertical = 16.dp),
    ) {
        Text(
            text = text,
            fontFamily = RsTokens.SecFontFamily,
            fontWeight = FontWeight.SemiBold,
            fontSize = 16.sp,
        )
    }
}

@Composable
private fun SecondaryPillButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val interactionSource = remember { MutableInteractionSource() }
    Button(
        onClick = onClick,
        interactionSource = interactionSource,
        modifier = modifier.fillMaxWidth().rsPressScale(interactionSource),
        shape = CircleShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = RsTokens.SurfaceElevated,
            contentColor = RsTokens.TextPrimary,
        ),
        contentPadding = PaddingValues(vertical = 16.dp),
    ) {
        Text(
            text = text,
            fontFamily = RsTokens.SecFontFamily,
            fontWeight = FontWeight.SemiBold,
            fontSize = 16.sp,
        )
    }
}

/** Import step's icon: a rounded square with a page glyph inside. */
@Composable
private fun FoundPagesIcon(modifier: Modifier = Modifier) {
    Box(
        modifier.size(64.dp).clip(RoundedCornerShape(18.dp)).background(RsTokens.PrimaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(26.dp, 32.dp).background(RsTokens.TextPrimary, RoundedCornerShape(3.dp)))
    }
}

@Composable
private fun ConnectStep(viewModel: OnboardingViewModel, syncViewModel: SyncViewModel = hiltViewModel()) {
    var showNextcloudDialog by remember { mutableStateOf(false) }
    var pendingCertTrust by remember { mutableStateOf<com.redisense.rediscan.sync.webdav.CertTrustRequest?>(null) }
    val connected by syncViewModel.connected.collectAsStateWithLifecycle()

    // Advance only once SyncViewModel confirms the connection actually succeeded — not on tap.
    LaunchedEffect(connected) {
        if (connected) viewModel.onConnectStepDone()
    }

    val consentLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        syncViewModel.onConsentResult(result.data)
    }
    LaunchedEffect(syncViewModel) {
        syncViewModel.pendingConsent.collect { intentSender ->
            try {
                consentLauncher.launch(IntentSenderRequest.Builder(intentSender).build())
            } catch (_: Exception) {
                syncViewModel.onConsentResult(null)
            }
        }
    }
    LaunchedEffect(syncViewModel) {
        syncViewModel.pendingCertTrust.collect { pendingCertTrust = it }
    }

    if (showNextcloudDialog) {
        NextcloudConnectDialog(
            onConnect = { serverUrl, username, appPassword ->
                showNextcloudDialog = false
                syncViewModel.onConnectNextcloudClicked(serverUrl, username, appPassword)
            },
            onDismiss = { showNextcloudDialog = false },
        )
    }

    pendingCertTrust?.let { request ->
        RsBottomDialog(
            title = "Untrusted certificate",
            onDismissRequest = { syncViewModel.onCertTrustDecision(false); pendingCertTrust = null },
            confirmLabel = "Trust",
            dismissLabel = "Cancel",
            onConfirm = { syncViewModel.onCertTrustDecision(true); pendingCertTrust = null },
        ) {
            Text(
                "The certificate for ${request.host} isn't signed by a known authority.\n\nFingerprint (SHA-256):\n${request.fingerprint}",
                fontFamily = RsTokens.SecFontFamily,
                fontSize = 14.sp,
                color = RsTokens.TextSecondary,
            )
        }
    }

    StepColumn {
        StepTitle(
            title = "Sync it, or don't",
            subtitle = "Everything syncs through your own storage. There's no RediScan server — ever.",
        )
        Spacer(Modifier.height(28.dp))
        RsGroupedCard {
            ProviderRow(
                name = "Google Drive",
                description = "Sync via your own account",
                logo = CoreUiR.drawable.ic_google_drive,
                onClick = syncViewModel::onConnectDriveClicked,
            )
            RsInsetDivider(startIndent = 58.dp, endIndent = 18.dp)
            ProviderRow(
                name = "Nextcloud",
                description = "Point at your own server",
                logo = CoreUiR.drawable.ic_nextcloud,
                onClick = { showNextcloudDialog = true },
            )
        }
        Spacer(Modifier.weight(1f))
        SecondaryPillButton(text = "Skip · stay local", onClick = viewModel::onConnectStepDone)
    }
}

@Composable
private fun ProviderRow(name: String, description: String, logo: Int, onClick: () -> Unit) {
    val interactionSource = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .rsPressScale(interactionSource)
            .clickable(interactionSource = interactionSource, indication = androidx.compose.material3.ripple(), onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(painterResource(id = logo), contentDescription = name, modifier = Modifier.size(28.dp))
        Spacer(Modifier.width(14.dp))
        Column {
            Text(
                text = name,
                fontFamily = RsTokens.SecFontFamily,
                fontWeight = FontWeight.SemiBold,
                fontSize = 16.sp,
                color = RsTokens.TextPrimary,
            )
            Text(
                text = description,
                fontFamily = RsTokens.SecFontFamily,
                fontSize = 13.sp,
                color = RsTokens.TextSecondary,
            )
        }
    }
}

@Composable
private fun ImportStep(viewModel: OnboardingViewModel) {
    val preview by viewModel.importPreview.collectAsStateWithLifecycle()
    val found = preview

    StepColumn {
        Spacer(Modifier.weight(1f))
        if (found != null) {
            FoundPagesIcon(Modifier.padding(bottom = 18.dp))
            StepTitle(
                title = "Found ${found.newPageCount} pages already in this folder",
                subtitle = "Looks like an existing RediScan library, or scans you copied in yourself. Import them as-is — nothing is modified.",
            )
            Spacer(Modifier.height(24.dp))
            PillButton(text = "Import ${found.newPageCount} pages", onClick = viewModel::confirmImport)
            Spacer(Modifier.height(12.dp))
            SecondaryPillButton(text = "Start fresh instead", onClick = viewModel::skipImport)
        } else {
            RsGroupedCard {
                Text(
                    "Checking for existing scans…",
                    fontFamily = RsTokens.SecFontFamily,
                    fontSize = 15.sp,
                    color = RsTokens.TextSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(24.dp),
                )
            }
        }
        Spacer(Modifier.weight(1f))
    }
}

@Composable
private fun CameraCompatibilityStep(viewModel: OnboardingViewModel) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val ready by viewModel.cameraCompatibilityReady.collectAsStateWithLifecycle()
    val compatibility by viewModel.cameraCompatibilityState.collectAsStateWithLifecycle()
    var permissionDenied by remember { mutableStateOf(false) }
    var automaticAttemptMade by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permissionDenied = !granted
        if (granted && lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            viewModel.runCameraCompatibilityCheck()
        }
    }

    LaunchedEffect(ready) {
        if (!ready || automaticAttemptMade || viewModel.cameraCompatibilityState.value.report != null) return@LaunchedEffect
        automaticAttemptMade = true
        if (Build.VERSION.SDK_INT < 33) return@LaunchedEffect
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            viewModel.runCameraCompatibilityCheck()
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_DESTROY) {
                viewModel.cancelCameraCompatibilityCheck()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.cancelCameraCompatibilityCheck()
        }
    }

    StepColumn {
        Spacer(Modifier.weight(1f))
        StepTitle(
            title = "Check your camera",
            subtitle = "RediScan can check which uncompressed camera sizes your device supports. This runs without a preview or test photos. You can skip it and run the check later in Settings.",
        )
        Spacer(Modifier.height(20.dp))

        RsGroupedCard {
            Column(
                modifier = Modifier.fillMaxWidth().padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                when {
                    !ready -> Text(
                        "Checking for saved camera results…",
                        fontFamily = RsTokens.SecFontFamily,
                        fontSize = 14.sp,
                        color = RsTokens.TextSecondary,
                        textAlign = TextAlign.Center,
                    )
                    compatibility.report != null -> {
                        val report = compatibility.report!!
                        val supportedCount = report.rows.count { it.status == com.redisense.rediscan.core.data.YuvSupportStatus.SUPPORTED }
                        Text(
                            "${report.deviceModel}: $supportedCount supported resolutions.",
                            fontFamily = RsTokens.SecFontFamily,
                            fontWeight = FontWeight.Medium,
                            fontSize = 15.sp,
                            color = RsTokens.TextPrimary,
                            textAlign = TextAlign.Center,
                        )
                    }
                    Build.VERSION.SDK_INT < 33 -> {
                        Text(
                            "The camera check requires Android 13 or later. You can continue setup.",
                            fontFamily = RsTokens.SecFontFamily,
                            fontSize = 14.sp,
                            color = RsTokens.TextSecondary,
                            textAlign = TextAlign.Center,
                        )
                    }
                    compatibility.running -> {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = RsTokens.PrimaryBlue,
                            trackColor = RsTokens.SurfaceElevated,
                        )
                        compatibility.progress?.let {
                            Text(
                                it,
                                fontFamily = RsTokens.SecFontFamily,
                                fontSize = 13.sp,
                                color = RsTokens.TextSecondary,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                    permissionDenied -> Text(
                        "Camera permission was declined. You can allow it and retry, or continue setup.",
                        fontFamily = RsTokens.SecFontFamily,
                        fontSize = 14.sp,
                        color = RsTokens.TextSecondary,
                        textAlign = TextAlign.Center,
                    )
                    compatibility.error != null -> Text(
                        compatibility.error!!,
                        fontFamily = RsTokens.SecFontFamily,
                        fontSize = 14.sp,
                        color = RsTokens.ErrorRed,
                        textAlign = TextAlign.Center,
                    )
                    else -> Text(
                        "The check did not run. You can retry or continue setup.",
                        fontFamily = RsTokens.SecFontFamily,
                        fontSize = 14.sp,
                        color = RsTokens.TextSecondary,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }

        if (ready && compatibility.report == null && !compatibility.running && Build.VERSION.SDK_INT >= 33) {
            Spacer(Modifier.height(16.dp))
            SecondaryPillButton(
                text = if (permissionDenied || compatibility.error != null) "Retry camera check" else "Start camera check",
                onClick = {
                    permissionDenied = false
                    if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                        viewModel.runCameraCompatibilityCheck()
                    } else {
                        permissionLauncher.launch(Manifest.permission.CAMERA)
                    }
                },
            )
        }

        Spacer(Modifier.weight(1f))
        PillButton(
            text = if (compatibility.report != null || Build.VERSION.SDK_INT < 33) "Finish setup" else "Skip and finish setup",
            onClick = viewModel::skipCameraCompatibilityCheck,
        )
    }
}
