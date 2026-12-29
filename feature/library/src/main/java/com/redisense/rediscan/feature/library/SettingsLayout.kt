package com.redisense.rediscan.feature.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.redisense.rediscan.core.data.CaptureMultiFrameMode
import com.redisense.rediscan.core.data.ImportSettingsPrefs
import com.redisense.rediscan.core.storage.StoredImageFormat
import com.redisense.rediscan.core.ui.RsInsetDivider
import com.redisense.rediscan.core.ui.RsSwitch
import com.redisense.rediscan.core.ui.RsTokens
import kotlin.math.roundToInt

@Composable
internal fun SettingsGroupTitle(title: String, details: String? = null) {
    Row(Modifier.fillMaxWidth().heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f).semantics { heading() })
        if (details != null) SettingsInfoButton(title, details)
    }
}

@Composable
internal fun SettingsPreferenceRow(
    title: String,
    summary: String,
    details: String? = null,
    onClick: (() -> Unit)? = null,
    summaryMaxLines: Int = 2,
    trailing: @Composable RowScope.() -> Unit,
) {
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp)
        .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
        .padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            if (summary.isNotEmpty()) Text(summary, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 3.dp),
                maxLines = summaryMaxLines, overflow = TextOverflow.Ellipsis)
        }
        if (details != null) SettingsInfoButton(title, details)
        trailing()
    }
}

@Composable
internal fun SettingsRowDivider() = RsInsetDivider(startIndent = 0.dp, endIndent = 0.dp)

@Composable
internal fun SettingsGroupDivider() {
    Spacer(Modifier.height(16.dp))
    SettingsRowDivider()
    Spacer(Modifier.height(8.dp))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsScanningSection(
    imageFormat: StoredImageFormat,
    heicSupported: Boolean?,
    jpegFreeEnabled: Boolean,
    multiFrameMode: CaptureMultiFrameMode,
    importDpi: Int,
    encodingNotice: String?,
    onFormatChange: (StoredImageFormat) -> Unit,
    onJpegFreeChange: (Boolean) -> Unit,
    onMultiFrameChange: (CaptureMultiFrameMode) -> Unit,
    onDpiChange: (Int) -> Unit,
    onCameraCompatibility: () -> Unit,
    showUncompressed: Boolean = BuildConfig.EXPERIMENTAL_PIXEL_CAPTURE,
    showFusion: Boolean = true,
    reviewAfterEachScan: Boolean = false,
    onReviewAfterEachScanChange: (Boolean) -> Unit = {},
) {
    SettingsGroupTitle("Scanning & image quality")
    SettingsPreferenceRow("Image format", "New scans and imports", SettingsHelp.IMAGE_FORMAT) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(StoredImageFormat.HEIC, StoredImageFormat.JPEG).forEach { format ->
                FilterChip(selected = imageFormat == format, onClick = { onFormatChange(format) },
                    enabled = format == StoredImageFormat.JPEG || heicSupported == true,
                    label = { Text(format.name, maxLines = 1) })
            }
        }
    }
    if (heicSupported == false) Text("HEIC unavailable. Using JPEG.", style = MaterialTheme.typography.bodySmall)
    encodingNotice?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    if (showUncompressed) {
        SettingsRowDivider()
        SettingsPreferenceRow("Uncompressed capture", "Supported uncompressed sizes", SettingsHelp.UNCOMPRESSED) {
            RsSwitch(jpegFreeEnabled, onJpegFreeChange, modifier = Modifier.semantics { contentDescription = "Uncompressed capture" })
        }
        SettingsRowDivider()
        SettingsPreferenceRow("Camera compatibility", "Check supported 2–50 MP sizes", SettingsHelp.COMPATIBILITY,
            onClick = onCameraCompatibility) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
        }
    }
    if (showFusion) {
        SettingsRowDivider()
        SettingsPreferenceRow("Frame fusion", "Reduce noise across frames", SettingsHelp.FUSION) {
            RsSwitch(multiFrameMode.fusionEnabled, { onMultiFrameChange(multiFrameMode.withFusionEnabled(it)) },
                modifier = Modifier.semantics { contentDescription = "Frame fusion" })
        }
    }
    SettingsRowDivider()
    SettingsPreferenceRow("HDR processing", "Balance bright and dark areas", SettingsHelp.HDR) {
        RsSwitch(multiFrameMode.hdrEnabled, { onMultiFrameChange(multiFrameMode.withHdrEnabled(it)) },
            modifier = Modifier.semantics { contentDescription = "HDR processing" })
    }
    SettingsRowDivider()
    SettingsPreferenceRow("Review after each scan", "Crop and save each page right away", SettingsHelp.REVIEW_AFTER_EACH_SCAN) {
        RsSwitch(reviewAfterEachScan, onReviewAfterEachScanChange,
            modifier = Modifier.semantics { contentDescription = "Review after each scan" })
    }
    SettingsRowDivider()
    Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 6.dp)) {
        val dpiLabel = if (importDpi == ImportSettingsPrefs.DPI_ADAPTIVE) "Adaptive" else "$importDpi DPI"
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Import quality", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            SettingsInfoButton("Import quality", SettingsHelp.IMPORT_QUALITY)
            Text(dpiLabel, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium)
        }
        val options = ImportSettingsPrefs.ALLOWED_DPIS
        val sliderColors = SliderDefaults.colors()
        Slider(value = options.indexOf(importDpi).coerceAtLeast(0).toFloat(),
            onValueChange = { onDpiChange(options[it.roundToInt().coerceIn(options.indices)]) },
            valueRange = 0f..options.lastIndex.toFloat(), steps = options.size - 2,
            thumb = { Box(Modifier.size(20.dp).background(MaterialTheme.colorScheme.primary, CircleShape)) },
            track = { state -> SliderDefaults.Track(sliderState = state, modifier = Modifier.height(4.dp),
                colors = sliderColors, thumbTrackGapSize = 0.dp, drawStopIndicator = null) })
        Text(
            if (importDpi == ImportSettingsPrefs.DPI_ADAPTIVE) {
                "Matches source image DPI; 300 DPI for vector PDFs."
            } else {
                "Caps at $importDpi DPI without upscaling lower-DPI scans."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun SettingsStorageSection(storagePath: String?, notice: String?) {
    SettingsInfoButton("App media folder", SettingsHelp.STORAGE + "\n\nLocation\n" + (storagePath ?: "Preparing storage…"),
        anchor = { show ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = show)
                    .padding(bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text("App media folder", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(
                        storagePath?.substringAfter("/storage/emulated/0/") ?: "Preparing storage…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 3.dp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = RsTokens.TextSecondary)
            }
        })
    Text(
        "Uninstalling deletes app-owned scans. Back up first.",
        style = MaterialTheme.typography.bodySmall,
        color = RsTokens.TextSecondary,
    )
    notice?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp)) }
}
