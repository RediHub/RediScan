package com.redisense.rediscan.feature.library

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redisense.rediscan.core.ui.RsCollapsingScaffold
import com.redisense.rediscan.core.ui.RsGroupedCard
import com.redisense.rediscan.core.ui.RsInsetDivider
import com.redisense.rediscan.core.ui.RsSectionHeader
import com.redisense.rediscan.core.ui.RsTokens
import com.redisense.rediscan.core.ui.R as CoreUiR

/**
 * Shown before an import actually runs (both the picker and share/open-with entry points route
 * through here) — asks whether the incoming file(s) should become a new document, or be appended
 * into an existing document/folder. "Existing" reuses [FolderPickerDialog] as-is: picking a folder
 * there means "new document in this folder", tapping a document row means "append into it".
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportDestinationScreen(
    currentFolderId: String?,
    onProceed: (folderId: String?, destDocId: String?, skipCornerDetection: Boolean) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    busy: Boolean = false,
    showCornerDetectionOption: Boolean = true,
) {
    var showFolderPicker by remember { mutableStateOf(false) }
    var skipCornerDetection by remember { mutableStateOf(false) }

    BackHandler(enabled = !showFolderPicker, onBack = onCancel)

    RsCollapsingScaffold(
        title = "Import",
        modifier = modifier,
        navigationIcon = {
            IconButton(onClick = onCancel) {
                Icon(
                    painter = painterResource(CoreUiR.drawable.ic_rs_back),
                    contentDescription = "Cancel",
                    tint = RsTokens.TextPrimary,
                    modifier = Modifier.size(22.dp),
                )
            }
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 4.dp, vertical = 8.dp),
        ) {
            if (busy) {
                Text(
                    "Preparing import…",
                    fontFamily = RsTokens.SecFontFamily,
                    color = RsTokens.TextSecondary,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            RsSectionHeader("Destination")
            RsGroupedCard {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = !busy) { onProceed(currentFolderId, null, skipCornerDetection) }
                        .padding(horizontal = 18.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Icon(
                        painter = painterResource(CoreUiR.drawable.ic_rs_import),
                        contentDescription = null,
                        tint = RsTokens.PrimaryBlueHigh,
                        modifier = Modifier.size(24.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "New document",
                            fontFamily = RsTokens.SecFontFamily,
                            fontWeight = FontWeight.Medium,
                            fontSize = 16.sp,
                            color = RsTokens.TextPrimary,
                        )
                        Text(
                            "Import as a brand-new document",
                            fontFamily = RsTokens.SecFontFamily,
                            fontSize = 13.sp,
                            color = RsTokens.TextSecondary,
                        )
                    }
                }
                RsInsetDivider(startIndent = 58.dp, endIndent = 18.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = !busy) { showFolderPicker = true }
                        .padding(horizontal = 18.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Icon(
                        painter = painterResource(CoreUiR.drawable.ic_rs_folder),
                        contentDescription = null,
                        tint = RsTokens.PrimaryBlueHigh,
                        modifier = Modifier.size(24.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "Existing document or folder",
                            fontFamily = RsTokens.SecFontFamily,
                            fontWeight = FontWeight.Medium,
                            fontSize = 16.sp,
                            color = RsTokens.TextPrimary,
                        )
                        Text(
                            "Add pages to an existing document, or choose a folder for the new document",
                            fontFamily = RsTokens.SecFontFamily,
                            fontSize = 13.sp,
                            color = RsTokens.TextSecondary,
                        )
                    }
                }
            }
            if (showCornerDetectionOption) {
                RsSectionHeader("Options")
                RsGroupedCard {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !busy) { skipCornerDetection = !skipCornerDetection }
                            .padding(horizontal = 18.dp, vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "Skip corner detection",
                                fontFamily = RsTokens.SecFontFamily,
                                fontWeight = FontWeight.Medium,
                                fontSize = 16.sp,
                                color = RsTokens.TextPrimary,
                            )
                            Text(
                                "Keep full images without auto-cropping",
                                fontFamily = RsTokens.SecFontFamily,
                                fontSize = 13.sp,
                                color = RsTokens.TextSecondary,
                            )
                        }
                        RsCircleCheckToggle(
                            checked = skipCornerDetection,
                        )
                    }
                }
            }
        }
    }

    if (showFolderPicker) {
        FolderPickerDialog(
            excludeFolderIds = emptySet(),
            onPicked = { folderId -> showFolderPicker = false; onProceed(folderId, null, skipCornerDetection) },
            onDismiss = { showFolderPicker = false },
            showDocuments = true,
            onDocumentPicked = { docId -> showFolderPicker = false; onProceed(null, docId, skipCornerDetection) },
            confirmLabel = "Import here",
        )
    }
}

@Composable
private fun RsCircleCheckToggle(checked: Boolean) {
    val bgColor by animateColorAsState(
        targetValue = if (checked) RsTokens.PrimaryBlue else Color.Transparent,
        animationSpec = tween(160),
        label = "circleToggleBg",
    )
    val checkScale by animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        animationSpec = tween(160),
        label = "circleToggleScale",
    )
    Box(
        modifier = Modifier
            .size(22.dp)
            .clip(CircleShape)
            .background(bgColor)
            .then(
                if (checked) Modifier
                else Modifier.border(1.75.dp, RsTokens.TextSecondary.copy(alpha = 0.65f), CircleShape),
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (checkScale > 0.01f) {
            Icon(
                imageVector = Icons.Filled.Check,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier
                    .size(14.dp)
                    .graphicsLayer { scaleX = checkScale; scaleY = checkScale },
            )
        }
    }
}
