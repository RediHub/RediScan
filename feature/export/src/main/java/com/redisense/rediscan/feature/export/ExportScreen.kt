package com.redisense.rediscan.feature.export

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.redisense.rediscan.core.ui.RsTokens
import com.redisense.rediscan.core.ui.rsPressScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Owns the whole export flow end-to-end: shows a spinner while [PdfExporter]
 * runs, launches the share sheet once the PDF(s) are ready, then pops
 * itself off the back stack — so returning from the share sheet lands back
 * on Library/Document Detail, not on this screen.
 */
@Composable
fun ExportScreen(
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: ExportViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LaunchedEffect(state) {
        val ready = state as? ExportUiState.Ready ?: return@LaunchedEffect
        // FileProvider.getUriForFile() touches getCacheDir() -> disk I/O,
        // StrictMode-confirmed — must not run on the main/Compose thread.
        val shareIntent = withContext(Dispatchers.IO) { buildShareIntent(context, ready.files) }
        context.startActivity(Intent.createChooser(shareIntent, "Share PDF"))
        onDone()
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(RsTokens.OledBlack),
        contentAlignment = Alignment.Center,
    ) {
        when (val current = state) {
            is ExportUiState.Preparing -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(color = RsTokens.PrimaryBlue)
                Text(
                    "Preparing PDF…",
                    fontFamily = RsTokens.SecFontFamily,
                    color = RsTokens.TextPrimary,
                    fontSize = 15.sp,
                    modifier = Modifier.padding(top = 16.dp),
                )
            }
            is ExportUiState.Ready -> Unit // handled by the LaunchedEffect above
            is ExportUiState.Failed -> Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(horizontal = 24.dp),
            ) {
                Text(
                    "Export failed: ${current.message}",
                    fontFamily = RsTokens.SecFontFamily,
                    color = RsTokens.TextPrimary,
                    fontSize = 15.sp,
                )
                val backInteraction = remember { MutableInteractionSource() }
                Box(
                    modifier = Modifier
                        .padding(top = 16.dp)
                        .height(44.dp)
                        .rsPressScale(backInteraction)
                        .clip(CircleShape)
                        .background(RsTokens.PrimaryBlue)
                        .clickable(interactionSource = backInteraction, indication = null, onClick = onDone)
                        .padding(horizontal = 24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "Back",
                        fontFamily = RsTokens.SecFontFamily,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        fontSize = 15.sp,
                    )
                }
            }
        }
    }
}

private fun buildShareIntent(context: Context, files: List<File>): Intent {
    val authority = "${context.packageName}.fileprovider"
    val uris = ArrayList(files.map { FileProvider.getUriForFile(context, authority, it) })
    return if (uris.size == 1) {
        Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uris[0])
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    } else {
        Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "application/pdf"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
