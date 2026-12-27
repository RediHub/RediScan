package com.redisense.rediscan.feature.library

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import com.redisense.rediscan.core.ui.FrostedAnchoredPanel

/** A tappable, focusable explanation anchored to the setting; Back or an outside tap dismisses it. */
@Composable
internal fun SettingsInfoButton(title: String, details: String, anchor: (@Composable (() -> Unit) -> Unit)? = null) {
    var expanded by remember { mutableStateOf(false) }
    var anchorBounds by remember { mutableStateOf(Rect.Zero) }
    val popupWidth = (LocalConfiguration.current.screenWidthDp - 32).coerceIn(1, 320).dp
    Box(modifier = Modifier.onGloballyPositioned { anchorBounds = it.boundsInRoot() }) {
        if (anchor != null) anchor { expanded = true } else IconButton(
            onClick = { expanded = true },
            modifier = Modifier.size(48.dp).semantics {
                stateDescription = if (expanded) "Details open" else "Show details"
            },
        ) {
            Icon(Icons.Filled.Info, contentDescription = "About $title",
                tint = canvasForeground(MaterialTheme.colorScheme.onSurfaceVariant), modifier = Modifier.size(20.dp))
        }
        FrostedAnchoredPanel(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            anchorBoundsInRoot = anchorBounds,
            maxWidth = popupWidth,
            maxHeight = 420.dp,
        ) {
            Column(Modifier.width(popupWidth).padding(horizontal = 18.dp, vertical = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, style = MaterialTheme.typography.titleSmall, color = Color(0xFFF3F3F6),
                        modifier = Modifier.weight(1f).semantics { heading() })
                    IconButton(onClick = { expanded = false }, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Filled.Close, contentDescription = "Close $title information", tint = Color.White)
                    }
                }
                SelectionContainer {
                    Text(details, style = MaterialTheme.typography.bodyMedium, color = Color(0xFFF3F3F6),
                        modifier = Modifier.padding(bottom = 12.dp))
                }
            }
        }
    }
}

internal object SettingsHelp {
    const val IMAGE_FORMAT = "Choose the format for newly saved scans and imports. Existing pages are not converted. Thumbnails remain JPEG. HEIC is available only when this device supports encoding it; otherwise scans use JPEG."
    const val UNCOMPRESSED = "Uses uncompressed YUV camera input, without an intermediate JPEG. Enabled by default on supported devices. Only verified uncompressed resolutions are offered, and capture never falls back to JPEG.\n\nRun Camera compatibility to check available sizes, including supported Samsung high-resolution modes. Turn this off to use JPEG capture. Saved pages still use the image format selected above. Requires Android 13 or later."
    const val COMPATIBILITY = "Test which detected camera resolutions support uncompressed YUV capture, from 2–50MP, and view saved results. Run this check to verify available sizes on this device."
    const val REVIEW_AFTER_EACH_SCAN = "When on, each capture opens crop review right away and Save goes straight to the document page view. Tap Scan there to add another page. When off (default), you can capture multiple pages before reviewing them together."
    const val FUSION = "Combines several frames to reduce image noise. You can use it together with HDR.\n\nSupported modes and frame count adapt to the device. If alignment or merging is unsuitable, the original frame is kept. Off by default."
    const val HDR = "Combines different exposures to balance bright and dark areas. You can use it together with frame fusion.\n\nSupported modes and frame count adapt to the device. If alignment or merging is unsuitable, the original frame is kept. Off by default."
    const val STORAGE = "Scans are saved in the location below. Android removes the app-owned media folder when you uninstall RediScan. Back up your scans before uninstalling."
    const val IMPORT_QUALITY = "DPI controls import resolution. Higher DPI can give sharper text, but creates larger files and takes longer to process. Lower DPI creates smaller files and imports faster. This setting does not change camera capture resolution."
    const val SYNC = "Connect Google Drive or Nextcloud (WebDAV) to sync your library. You can sync now, pause or resume syncing, and see account storage usage when available.\n\nUnlinking stops sync until you connect again. Your scans stay on this device."
    const val DEVICES = "View devices associated with your synced library and identify the current device."
    const val LOGS = "View recent capture, OCR, image processing, camera compatibility, encoder and storage messages. These details can help diagnose problems."
    const val APP_UPDATES = "RediScan checks GitHub Releases every 6 hours on Wi-Fi or mobile data, verifies the download's SHA-256 and signing certificate, and installs silently when the app is idle in the background (Android 12+).\n\nIf prompted, enable Install unknown apps for RediScan. On Samsung phones, make sure Auto Blocker is turned off so self-updates can run."
}
