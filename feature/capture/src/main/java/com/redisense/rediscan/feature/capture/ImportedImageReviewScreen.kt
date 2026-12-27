package com.redisense.rediscan.feature.capture

import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.compose.runtime.LaunchedEffect
import com.redisense.rediscan.core.ui.RsTokens
import kotlinx.coroutines.delay

@Composable
fun ImportedImageReviewScreen(
    onCancel: () -> Unit,
    onSave: (List<String>, com.redisense.rediscan.core.imaging.EnhanceMode) -> Unit,
    modifier: Modifier = Modifier,
    onNavigateBack: () -> Unit = onCancel,
    viewModel: ImportedImageReviewViewModel = hiltViewModel(),
) {
    val pages by viewModel.pages.collectAsStateWithLifecycle()
    val activeIndex by viewModel.activeIndex.collectAsStateWithLifecycle()
    val loading by viewModel.loading.collectAsStateWithLifecycle()
    val prepareProgress by viewModel.prepareProgress.collectAsStateWithLifecycle()
    val saving by viewModel.saving.collectAsStateWithLifecycle()
    val saveProgress by viewModel.saveProgress.collectAsStateWithLifecycle()
    val operationBusy by viewModel.operationBusy.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val missingDrafts by viewModel.missingDrafts.collectAsStateWithLifecycle()
    val handoffUris by viewModel.handoffUris.collectAsStateWithLifecycle()
    val enhanceMode by viewModel.enhanceMode.collectAsStateWithLifecycle()
    val maskRevision by viewModel.maskRevision.collectAsStateWithLifecycle()
    val view = LocalView.current
    BackHandler(enabled = true) { if (!saving && handoffUris == null) onNavigateBack() }
    LaunchedEffect(handoffUris) {
        val uris = handoffUris ?: return@LaunchedEffect
        val feedback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.CONFIRM
        } else {
            HapticFeedbackConstants.KEYBOARD_TAP
        }
        view.performHapticFeedback(feedback)
        delay(360)
        onSave(uris, viewModel.handoffEnhanceMode)
    }

    when {
        loading -> Box(modifier.fillMaxSize().background(RsTokens.OledBlack), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                val (done, total) = prepareProgress
                if (total > 0) {
                    LinearProgressIndicator(
                        progress = { done.toFloat() / total.coerceAtLeast(1) },
                        modifier = Modifier.width(200.dp),
                        color = RsTokens.PrimaryBlue,
                    )
                    Text(
                        "Preparing $done of $total images…",
                        color = RsTokens.TextPrimary,
                        modifier = Modifier.padding(top = 16.dp),
                    )
                } else {
                    CircularProgressIndicator(color = RsTokens.PrimaryBlue)
                    Text(
                        "Preparing images…",
                        color = RsTokens.TextPrimary,
                        modifier = Modifier.padding(top = 16.dp),
                    )
                }
            }
        }
        pages.isNotEmpty() -> Column(modifier.fillMaxSize().background(RsTokens.OledBlack)) {
            if (error != null) {
                Column(modifier = Modifier.statusBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(error!!, color = MaterialTheme.colorScheme.error)
                    if (missingDrafts.isNotEmpty()) {
                        TextButton(onClick = viewModel::retry, enabled = !saving && !operationBusy) { Text("Restore missing image") }
                    }
                }
            }
            CaptureReviewScreen(
                pages = pages,
                activeIndex = activeIndex,
                onSelectPage = viewModel::selectPage,
                onQuadChanged = viewModel::updateQuad,
                onCropModeChanged = viewModel::setCropMode,
                onSaveAll = viewModel::save,
                onDeleteActive = viewModel::deleteActive,
                onRetakeActive = {},
                onRotateActive = viewModel::rotate,
                onSelectAllActive = viewModel::selectAll,
                onRedetectActive = viewModel::redetect,
                onBackToCamera = onCancel,
                modifier = Modifier.weight(1f),
                reviewTitle = "Image ${activeIndex + 1} of ${pages.size}",
                backLabel = "Cancel import",
                backDescription = "Cancel image import",
                saveLabel = "Save",
                showRetakeAction = false,
                saving = saving,
                saveProgress = saveProgress,
                saveCompleted = handoffUris != null,
                backEnabled = !saving && handoffUris == null,
                saveEnabled = !operationBusy && missingDrafts.isEmpty(),
                enhanceMode = enhanceMode,
                onEnhanceModeSelected = viewModel::selectEnhanceMode,
                maskRevision = maskRevision,
            )
        }
        else -> Box(modifier.fillMaxSize().background(RsTokens.OledBlack), contentAlignment = Alignment.Center) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.padding(24.dp),
            ) {
                Text(error ?: "No images left to review", color = MaterialTheme.colorScheme.onSurface)
                Spacer(Modifier.height(12.dp))
                if (error != null) {
                    Button(onClick = viewModel::retry, enabled = !saving) { Text("Retry") }
                } else {
                    Button(onClick = viewModel::save, enabled = !saving && !operationBusy) {
                        Text(if (saving) "Preparing…" else "Continue import")
                    }
                }
                TextButton(onClick = onCancel, enabled = !saving) { Text("Cancel") }
            }
        }
    }
}
