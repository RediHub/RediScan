package com.redisense.rediscan.feature.library

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.redisense.rediscan.core.ui.FrostedDropdownMenu
import com.redisense.rediscan.core.ui.FrostedMenuItem
import com.redisense.rediscan.core.ui.LocalFloatingBarBottomPadding
import com.redisense.rediscan.core.ui.RsCollapsingScaffold
import com.redisense.rediscan.core.ui.RsTokens
import com.redisense.rediscan.core.ui.RsTooltipIconButton
import com.redisense.rediscan.core.ui.R as CoreUiR

@Composable
fun RecentsScreen(
    onNavigateToDocument: (String) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: RecentsViewModel = hiltViewModel(),
) {
    LibraryChrome {
        val rows by viewModel.rows.collectAsStateWithLifecycle(minActiveState = Lifecycle.State.CREATED)
        val selectedDetails by viewModel.selectedDetails.collectAsStateWithLifecycle()
        val floatingNavBottom = LocalFloatingBarBottomPadding.current

        RsCollapsingScaffold(
            title = "Recents",
            subtitle = "Recently modified",
            modifier = modifier,
        ) {
            if (rows.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("No recent scans", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 4.dp, end = 4.dp, top = 48.dp, bottom = 24.dp + floatingNavBottom),
                ) {
                    itemsIndexed(rows, key = { _, row -> row.id }) { index, row ->
                        val shape = when {
                            rows.size == 1 -> RoundedCornerShape(RsTokens.CardCornerRadius)
                            index == 0 -> RoundedCornerShape(topStart = RsTokens.CardCornerRadius, topEnd = RsTokens.CardCornerRadius)
                            index == rows.lastIndex -> RoundedCornerShape(bottomStart = RsTokens.CardCornerRadius, bottomEnd = RsTokens.CardCornerRadius)
                            else -> RectangleShape
                        }
                        Box(
                            modifier = Modifier
                                .clip(shape)
                                .background(RsTokens.CardSurface),
                        ) {
                            LibraryRowItem(
                                thumbnailUri = row.thumbnailUri,
                                name = row.name,
                                identityLine = row.identityLine,
                                timeLine = row.timeLine,
                                isFolder = false,
                                selected = false,
                                selectionMode = false,
                                onClick = { onNavigateToDocument(row.id) },
                                onLongClick = {},
                                hasConflict = row.hasConflict,
                                showDivider = index < rows.lastIndex,
                                trailingContent = {
                                    var menuExpanded by remember { mutableStateOf(false) }
                                    var anchorBounds by remember { mutableStateOf(Rect.Zero) }
                                    Box(modifier = Modifier.onGloballyPositioned { anchorBounds = it.boundsInRoot() }) {
                                        RsTooltipIconButton(
                                            tooltip = "More options",
                                            onClick = { menuExpanded = true },
                                        ) {
                                            Icon(
                                                painter = painterResource(CoreUiR.drawable.ic_rs_more),
                                                contentDescription = null,
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }
                                        FrostedDropdownMenu(
                                            expanded = menuExpanded,
                                            onDismissRequest = { menuExpanded = false },
                                            anchorBoundsInRoot = anchorBounds,
                                            items = listOf(
                                                FrostedMenuItem(
                                                    label = "Details",
                                                    onClick = { viewModel.loadDocumentDetails(row.id) },
                                                ),
                                            ),
                                        )
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
        selectedDetails?.let { details ->
            DocumentDetailsDialog(
                details = details,
                onDismiss = viewModel::dismissDocumentDetails,
            )
        }
    }
}
