package com.redisense.rediscan.feature.library

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.redisense.rediscan.core.ui.RsTokens
import com.redisense.rediscan.core.ui.R as CoreUiR

/** Mirrors ImageExportScreen's spinner-then-pop shape — no share sheet here, just lands wherever [onImported] sends it once done. */
@Composable
fun ImportScreen(
    onImported: (docIds: List<String>) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: ImportViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    LaunchedEffect(state) {
        val done = state as? ImportUiState.Done ?: return@LaunchedEffect
        onImported(done.docIds)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(RsTokens.OledBlack),
        contentAlignment = Alignment.Center,
    ) {
            when (val current = state) {
                is ImportUiState.Importing -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (current.total > 0) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            LinearProgressIndicator(
                                progress = { current.current / current.total.toFloat() },
                                modifier = Modifier.width(160.dp),
                                color = RsTokens.PrimaryBlue,
                            )
                            ImportControlButtons(onPause = viewModel::pause, onCancel = viewModel::cancel)
                        }
                        Text(
                            "Importing ${current.current} of ${current.total} pages…",
                            color = RsTokens.TextPrimary,
                            modifier = Modifier.padding(top = 16.dp),
                        )
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(color = RsTokens.PrimaryBlue)
                            ImportControlButtons(onPause = viewModel::pause, onCancel = viewModel::cancel)
                        }
                        Text(
                            "Importing…",
                            color = RsTokens.TextPrimary,
                            modifier = Modifier.padding(top = 16.dp),
                        )
                    }
                }
                is ImportUiState.Paused -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (current.total > 0) {
                        LinearProgressIndicator(
                            progress = { current.current / current.total.toFloat() },
                            modifier = Modifier.width(160.dp),
                            color = RsTokens.PrimaryBlue,
                        )
                        Text(
                            "Paused — ${current.current} of ${current.total} pages",
                            color = RsTokens.TextPrimary,
                            modifier = Modifier.padding(top = 16.dp),
                        )
                    } else {
                        Text(
                            "Paused",
                            color = RsTokens.TextPrimary,
                            modifier = Modifier.padding(top = 16.dp),
                        )
                    }
                    Row(modifier = Modifier.padding(top = 8.dp)) {
                        TextButton(colors = androidx.compose.material3.ButtonDefaults.textButtonColors(contentColor = canvasForeground(MaterialTheme.colorScheme.primary)), onClick = viewModel::resume) { Text("Resume") }
                        TextButton(colors = androidx.compose.material3.ButtonDefaults.textButtonColors(contentColor = canvasForeground(MaterialTheme.colorScheme.primary)), onClick = viewModel::cancel) { Text("Cancel") }
                    }
                }
                is ImportUiState.Done -> Unit // handled by the LaunchedEffect above
                is ImportUiState.Failed -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Import failed: ${current.message}", style = MaterialTheme.typography.bodyLarge, color = RsTokens.TextPrimary)
                    TextButton(colors = androidx.compose.material3.ButtonDefaults.textButtonColors(contentColor = RsTokens.PrimaryBlueHigh), onClick = { onImported(emptyList()) }) { Text("Back") }
                }
            }
        }
}

@Composable
private fun ImportControlButtons(onPause: () -> Unit, onCancel: () -> Unit) {
    IconButton(onClick = onPause) {
        Icon(Icons.Filled.Pause, contentDescription = "Pause import", tint = RsTokens.TextPrimary)
    }
    IconButton(onClick = onCancel) {
        Icon(
            painter = painterResource(CoreUiR.drawable.ic_rs_close),
            contentDescription = "Cancel import",
            tint = RsTokens.ErrorRed,
            modifier = Modifier.size(20.dp),
        )
    }
}
