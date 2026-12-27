package com.redisense.rediscan.feature.library

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.redisense.rediscan.core.storage.StoredImageFormat
import com.redisense.rediscan.core.ui.RsCollapsingScaffold
import com.redisense.rediscan.core.ui.RsGroupedCard
import com.redisense.rediscan.core.ui.RsTokens
import com.redisense.rediscan.core.ui.R as CoreUiR

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogsScreen(
    onNavigateBack: () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val lastCapture by viewModel.lastCapture.collectAsStateWithLifecycle()
    val lastProcessing by viewModel.lastProcessing.collectAsStateWithLifecycle()
    val lastOcr by viewModel.lastOcr.collectAsStateWithLifecycle()
    val livePreview by viewModel.livePreview.collectAsStateWithLifecycle()
    val mlBackend by viewModel.mlBackend.collectAsStateWithLifecycle()
    val stillTrace by viewModel.stillTrace.collectAsStateWithLifecycle()
    val cameraStartupEvents by viewModel.cameraStartupEvents.collectAsStateWithLifecycle()
    val cameraCompatibility by viewModel.cameraCompatibility.collectAsStateWithLifecycle()
    val imageFormat by viewModel.imageFormat.collectAsStateWithLifecycle()
    val heicSupported by viewModel.heicSupported.collectAsStateWithLifecycle()
    val encodingNotice by viewModel.encodingNotice.collectAsStateWithLifecycle()
    val storagePath by viewModel.storagePath.collectAsStateWithLifecycle()
    val storageNotice by viewModel.storageNotice.collectAsStateWithLifecycle()
    val context = LocalContext.current

    val hasDiagnostics = lastCapture != null || lastProcessing != null || lastOcr != null || livePreview != null ||
        mlBackend != null || stillTrace != null || cameraStartupEvents.isNotEmpty() ||
        cameraCompatibility != null || encodingNotice != null || storageNotice != null

    val formatLabel = if (imageFormat == StoredImageFormat.HEIC) {
        "${imageFormat.name} (${viewModel.heicEncoderDescription})"
    } else imageFormat.name

    fun buildClipboardLogs(): String = buildString {
        lastCapture?.let { appendLine("Last capture:\n$it\n") }
        lastProcessing?.let { appendLine("Last saved page:\n$it\n") }
        lastOcr?.let { appendLine("Last OCR:\n$it\n") }
        livePreview?.let { appendLine("Live camera preview:\n$it\n") }
        mlBackend?.let { appendLine("ML detector backend:\n$it\n") }
        stillTrace?.let { appendLine("Still detection trace:\n$it\n") }
        if (cameraStartupEvents.isNotEmpty()) {
            appendLine("Camera startup trace:")
            cameraStartupEvents.forEach { appendLine(it) }
            appendLine()
        }
        cameraCompatibility?.let { appendLine("Camera compatibility:\n$it\n") }
        appendLine("Image format: $formatLabel")
        if (imageFormat == StoredImageFormat.HEIC && heicSupported == false) {
            appendLine("Encoder status: HEIC encoding is unavailable; scans use JPEG.")
        }
        encodingNotice?.let { appendLine("Encoder notice: $it") }
        storagePath?.let { appendLine("Storage location: $it") }
        storageNotice?.let { appendLine("Storage notice: $it") }
    }.trim()

    RsCollapsingScaffold(
        title = "Logs",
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
        actions = {
            TextButton(
                onClick = {
                    val clipboard = context.getSystemService(ClipboardManager::class.java)
                    clipboard?.setPrimaryClip(ClipData.newPlainText("RediScan Logs", buildClipboardLogs()))
                    Toast.makeText(context, "Logs copied", Toast.LENGTH_SHORT).show()
                },
            ) {
                Text(
                    text = "Copy logs",
                    color = RsTokens.PrimaryBlueHigh,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        },
    ) {
        SelectionContainer {
            Column(
                modifier = Modifier.fillMaxSize().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 4.dp, vertical = 8.dp),
            ) {
                RsGroupedCard {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (!hasDiagnostics) {
                            Text("No diagnostics yet.", style = MaterialTheme.typography.bodyLarge, color = RsTokens.TextPrimary)
                            Text("Capture, processing, OCR, and storage details will appear here when available.",
                                style = MaterialTheme.typography.bodyMedium, color = RsTokens.TextSecondary)
                        }

                        lastCapture?.let { LogRow("Last capture", it) }
                        lastProcessing?.let { LogRow("Last saved page", it) }
                        lastOcr?.let { LogRow("Last OCR", it) }
                        livePreview?.let { LogRow("Live camera preview", it) }
                        mlBackend?.let { LogRow("ML detector backend", it) }
                        stillTrace?.let { LogRow("Still detection trace", it) }
                        if (cameraStartupEvents.isNotEmpty()) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    "Camera startup trace",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = canvasForeground(MaterialTheme.colorScheme.onSurfaceVariant),
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = cameraStartupEvents.joinToString("\n"),
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.sp,
                                        lineHeight = 16.sp,
                                    ),
                                    color = canvasForeground(MaterialTheme.colorScheme.onSurface),
                                )
                            }
                        }
                        cameraCompatibility?.let { LogRow("Camera compatibility", it) }

                        LogRow("Image format", formatLabel)
                        if (imageFormat == StoredImageFormat.HEIC && heicSupported == false) {
                            LogRow("Encoder status", "HEIC encoding is unavailable; scans use JPEG.")
                        }
                        encodingNotice?.let { LogRow("Encoder notice", it, isNotice = true) }
                        storagePath?.let { LogRow("Storage location", it) }
                        storageNotice?.let { LogRow("Storage notice", it, isNotice = true) }
                    }
                }
            }
        }
    }
}

@Composable
private fun LogRow(label: String, value: String, isNotice: Boolean = false) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = canvasForeground(MaterialTheme.colorScheme.onSurfaceVariant))
        Spacer(Modifier.height(2.dp))
        Text(value, style = MaterialTheme.typography.bodyMedium,
            color = if (isNotice) MaterialTheme.colorScheme.error else canvasForeground(MaterialTheme.colorScheme.onSurface))
    }
}
