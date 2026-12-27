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
 * Mirrors [ExportScreen] exactly, for single/multi-page image (JPEG/PNG) export instead of PDF —
 * spinner while [ImageExporter] runs, share sheet once ready, pops itself off the back stack.
 */
@Composable
fun ImageExportScreen(
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: ImageExportViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LaunchedEffect(state) {
        val ready = state as? ImageExportUiState.Ready ?: return@LaunchedEffect
        // FileProvider.getUriForFile() touches getCacheDir() -> disk I/O, must not run on main.
        val shareIntent = withContext(Dispatchers.IO) { buildImageShareIntent(context, ready.files, ready.mime) }
        context.startActivity(Intent.createChooser(shareIntent, "Share image"))
        onDone()
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(RsTokens.OledBlack),
        contentAlignment = Alignment.Center,
    ) {
        when (val current = state) {
            is ImageExportUiState.Preparing -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(color = RsTokens.PrimaryBlue)
                Text(
                    "Preparing image…",
                    fontFamily = RsTokens.SecFontFamily,
                    color = RsTokens.TextPrimary,
                    fontSize = 15.sp,
                    modifier = Modifier.padding(top = 16.dp),
                )
            }
            is ImageExportUiState.Ready -> Unit // handled by the LaunchedEffect above
            is ImageExportUiState.Failed -> Column(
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

private fun buildImageShareIntent(context: Context, files: List<File>, mime: String): Intent {
    val authority = "${context.packageName}.fileprovider"
    val uris = ArrayList(files.map { FileProvider.getUriForFile(context, authority, it) })
    return if (uris.size == 1) {
        Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uris[0])
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    } else {
        Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = mime
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
