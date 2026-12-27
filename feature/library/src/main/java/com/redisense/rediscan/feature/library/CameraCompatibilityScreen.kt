package com.redisense.rediscan.feature.library

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.redisense.rediscan.core.data.CameraCompatibilityReport
import com.redisense.rediscan.core.data.YuvSupportStatus
import com.redisense.rediscan.core.ui.RsCollapsingScaffold
import com.redisense.rediscan.core.ui.RsGroupedCard
import com.redisense.rediscan.core.ui.RsInsetDivider
import com.redisense.rediscan.core.ui.RsTokens
import com.redisense.rediscan.core.ui.R as CoreUiR
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CameraCompatibilityScreen(onNavigateBack: () -> Unit, viewModel: SettingsViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val compatibilityTest by viewModel.compatibilityTestState.collectAsStateWithLifecycle()
    var cameraPermissionDenied by remember { mutableStateOf(false) }
    val cameraPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        cameraPermissionDenied = !granted
        if (granted && lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            viewModel.runCameraCompatibilityTest()
        }
    }
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_DESTROY) viewModel.cancelCameraCompatibilityTest()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.cancelCameraCompatibilityTest()
        }
    }

    RsCollapsingScaffold(
        title = "Camera compatibility",
        navigationIcon = {
            IconButton(onClick = onNavigateBack) {
                Icon(
                    painter = painterResource(CoreUiR.drawable.ic_rs_back),
                    contentDescription = "Back",
                    tint = RsTokens.TextPrimary,
                    modifier = Modifier.size(22.dp),
                )
            }
        },
    ) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 4.dp, vertical = 8.dp)) {
            RsGroupedCard {
                Column(Modifier.padding(16.dp)) {
                    Text("Checks detected resolutions from 2–50MP. Activates the rear camera without a preview or test photos. Results are saved for this device.",
                        style = MaterialTheme.typography.bodyMedium, color = RsTokens.TextPrimary)
                    Spacer(Modifier.height(6.dp))
                    Text("High-resolution modes use the main W lens on phones with multiple rear lenses. Lower resolutions keep automatic lens switching.",
                        style = MaterialTheme.typography.bodySmall, color = RsTokens.TextSecondary)
                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(contentColor = RsTokens.PrimaryBlueHigh), onClick = {
                        cameraPermissionDenied = false
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                            viewModel.runCameraCompatibilityTest()
                        } else cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                    }, enabled = !compatibilityTest.running && android.os.Build.VERSION.SDK_INT >= 33) {
                        Text(if (compatibilityTest.report == null) "Run compatibility check" else "Run compatibility check again")
                    }
                    if (android.os.Build.VERSION.SDK_INT < 33) {
                        Text(
                            "Requires Android 13+ — using standard JPEG capture on this device.",
                            style = MaterialTheme.typography.bodySmall,
                            color = RsTokens.TextSecondary,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                    if (cameraPermissionDenied) Text("Allow Camera permission to run this test.", color = RsTokens.ErrorRed)
                    if (compatibilityTest.running) {
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp), color = RsTokens.PrimaryBlue)
                        compatibilityTest.progress?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = RsTokens.TextSecondary) }
                        TextButton(colors = androidx.compose.material3.ButtonDefaults.textButtonColors(contentColor = RsTokens.PrimaryBlueHigh), onClick = viewModel::cancelCameraCompatibilityTest) { Text("Cancel test") }
                    } else {
                        compatibilityTest.error?.let { Text(it, color = RsTokens.ErrorRed) }
                        compatibilityTest.report?.let { CameraCompatibilityTable(it) }
                    }
                }
            }
        }
    }
}

@Composable
private fun CameraCompatibilityTable(report: CameraCompatibilityReport) {
    Spacer(Modifier.height(12.dp))
    Text("${report.deviceModel} · Rear camera", style = MaterialTheme.typography.titleSmall, color = RsTokens.TextPrimary)
    Text("Last test: ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(report.completedAtMs))}",
        style = MaterialTheme.typography.bodySmall, color = RsTokens.TextSecondary)
    Text("A check means the YUV session passed. A cross means unavailable. A dash means not tested. Capture also verifies the actual image size.",
        style = MaterialTheme.typography.bodySmall, color = RsTokens.TextSecondary)
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text("Resolution", Modifier.weight(3f), style = MaterialTheme.typography.labelLarge, color = RsTokens.TextPrimary)
        Text("YUV", Modifier.weight(1f), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelLarge, color = RsTokens.TextPrimary)
    }
    RsInsetDivider(startIndent = 0.dp, endIndent = 0.dp)
    report.rows.forEach { row ->
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(3f)) {
                Text("${row.label} · ${row.width}×${row.height}", style = MaterialTheme.typography.bodyMedium, color = RsTokens.TextPrimary)
                Text(row.detail, style = MaterialTheme.typography.bodySmall, color = RsTokens.TextSecondary)
            }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                when (row.status) {
                    YuvSupportStatus.SUPPORTED -> Icon(painterResource(CoreUiR.drawable.ic_rs_check), "YUV supported", tint = RsTokens.PrimaryBlueHigh, modifier = Modifier.size(20.dp))
                    YuvSupportStatus.UNSUPPORTED -> Icon(painterResource(CoreUiR.drawable.ic_rs_close), "YUV unsupported", tint = RsTokens.ErrorRed, modifier = Modifier.size(18.dp))
                    YuvSupportStatus.NOT_TESTED -> Text("—", style = MaterialTheme.typography.titleMedium, color = RsTokens.TextSecondary)
                }
            }
        }
        RsInsetDivider(startIndent = 0.dp, endIndent = 0.dp)
    }
}

