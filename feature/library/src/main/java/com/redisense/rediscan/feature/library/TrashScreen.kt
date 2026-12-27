package com.redisense.rediscan.feature.library

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.res.painterResource
import com.redisense.rediscan.core.ui.FrostedFloatingPillBar
import com.redisense.rediscan.core.ui.LocalFloatingBarBottomPadding
import com.redisense.rediscan.core.ui.RsBottomDialog
import com.redisense.rediscan.core.ui.RsCollapsingScaffold
import com.redisense.rediscan.core.ui.RsSelectionCircle
import com.redisense.rediscan.core.ui.RsSineInOut80
import com.redisense.rediscan.core.ui.RsTokens
import com.redisense.rediscan.core.ui.RsTooltipIconButton
import com.redisense.rediscan.core.ui.R as CoreUiR
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.RestoreFromTrash
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import com.redisense.rediscan.core.ui.FrostedDropdownMenu
import com.redisense.rediscan.core.ui.FrostedMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrashScreen(
    onSelectionModeChanged: (Boolean) -> Unit,
    viewModel: TrashViewModel = hiltViewModel(),
) {
    LibraryChrome {
    val rows by viewModel.rows.collectAsStateWithLifecycle(minActiveState = Lifecycle.State.CREATED)
    val selectedDetails by viewModel.selectedDetails.collectAsStateWithLifecycle()
    val selectedIds by viewModel.selectedIds.collectAsStateWithLifecycle()
    val selectionMode by viewModel.selectionMode.collectAsStateWithLifecycle()
    LaunchedEffect(selectionMode) { onSelectionModeChanged(selectionMode) }
    var confirmEmptyTrash by remember { mutableStateOf(false) }
    var confirmDeleteSelected by remember { mutableStateOf(false) }
    val operationError by viewModel.operationError.collectAsStateWithLifecycle()
    val operationBusy by viewModel.operationBusy.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(operationError) {
        operationError?.let { snackbar.showSnackbar(it); viewModel.dismissOperationError() }
    }
    BackHandler(enabled = selectionMode) { viewModel.exitSelectionMode() }

    val floatingNavBottom = LocalFloatingBarBottomPadding.current
    val trashBackdropLayer = rememberGraphicsLayer()
    var trashLayerOrigin by remember { mutableStateOf(Offset.Zero) }
    var selectionBarOrigin by remember { mutableStateOf(Offset.Zero) }

    Box(modifier = Modifier.fillMaxSize()) {
    RsCollapsingScaffold(
        title = if (selectionMode) "${selectedIds.size} selected" else "Recently deleted",
        subtitle = if (selectionMode) " " else "Items are kept for 30 days",
        expanded = true,
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { trashLayerOrigin = it.positionInRoot() }
            .drawWithContent {
                if (selectionMode) {
                    trashBackdropLayer.record { this@drawWithContent.drawContent() }
                    drawLayer(trashBackdropLayer)
                } else {
                    drawContent()
                }
            },
        navigationIcon = if (selectionMode) {
            {
                RsSelectionCircle(
                    selected = selectedIds.size == rows.size && rows.isNotEmpty(),
                    size = 22.dp,
                    modifier = Modifier.padding(start = 12.dp, end = 8.dp),
                )
            }
        } else null,
        actions = {
            if (selectionMode) {
                TextButton(onClick = viewModel::exitSelectionMode) {
                    Text("Cancel", color = RsTokens.PrimaryBlueHigh, fontWeight = FontWeight.SemiBold)
                }
            } else if (rows.isNotEmpty()) {
                RsTooltipIconButton(
                    tooltip = "Empty Trash",
                    onClick = { confirmEmptyTrash = true },
                    enabled = !operationBusy,
                ) {
                    Icon(
                        painter = painterResource(CoreUiR.drawable.ic_rs_trash),
                        contentDescription = null,
                        tint = RsDeleteRed,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        },
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
        if (confirmEmptyTrash) {
            RsBottomDialog(
                title = "Empty Trash?",
                onDismissRequest = { confirmEmptyTrash = false },
                confirmLabel = "Delete all",
                isDestructive = true,
                onConfirm = { viewModel.emptyTrash(); confirmEmptyTrash = false },
            ) {
                Text(
                    "Permanently deletes everything in Trash. This can't be undone.",
                    color = LibraryMutedText,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        if (confirmDeleteSelected) {
            RsBottomDialog(
                title = "Delete ${selectedIds.size} item${if (selectedIds.size == 1) "" else "s"} permanently?",
                onDismissRequest = { confirmDeleteSelected = false },
                confirmLabel = "Delete",
                isDestructive = true,
                onConfirm = { viewModel.deleteSelectedPermanently(); confirmDeleteSelected = false },
            ) {
                Text(
                    "This can't be undone. Everything else in Trash keeps waiting out its own countdown.",
                    color = LibraryMutedText,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }

        if (rows.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                Text("Trash is empty", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            val listState = rememberLazyListState()
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .dragSelectAfterLongPress(
                        listState = listState,
                        orderedIds = rows.map { "${it.kind}:${it.id}" },
                        currentSelection = {
                            rows.filter { it.id in selectedIds }.mapTo(mutableSetOf()) { "${it.kind}:${it.id}" }
                        },
                        onSelectionChange = { keys ->
                            viewModel.setSelectedIds(keys.mapTo(mutableSetOf()) { it.substringAfter(':') })
                        },
                    ),
                contentPadding = PaddingValues(start = 4.dp, end = 4.dp, top = 48.dp, bottom = 104.dp + floatingNavBottom),
            ) {
                itemsIndexed(rows, key = { _, it -> "${it.kind}:${it.id}" }) { index, row ->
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
                        TrashRowItem(
                            row = row,
                            selected = row.id in selectedIds,
                            selectionMode = selectionMode,
                            onRestore = viewModel::restore,
                            onDetails = if (row.kind == TrashKind.DOCUMENT) { { viewModel.loadDocumentDetails(row.id) } } else null,
                            onDelete = { viewModel.deletePermanently(row) },
                            enabled = !operationBusy,
                            showDivider = index < rows.lastIndex,
                            onClick = { viewModel.onRowClicked(row.id) },
                            onLongClick = null,
                        )
                    }
                }
                item {
                    Row(
                        Modifier.padding(top = 16.dp).clip(RoundedCornerShape(RsTokens.CardCornerRadius)).background(LibrarySurface).padding(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(Icons.Filled.Info, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                        Text("Restore an item to return it to your Library. Items remaining here are automatically deleted after 30 days.",
                            style = MaterialTheme.typography.bodySmall, color = LibraryMutedText)
                    }
                }
            }
        }
        SnackbarHost(snackbar, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp + floatingNavBottom))
        }
    }
    selectedDetails?.let { details ->
        DocumentDetailsDialog(
            details = details,
            onDismiss = viewModel::dismissDocumentDetails,
        )
    }
    AnimatedVisibility(
        visible = selectionMode,
        enter = slideInVertically(tween(260, easing = RsSineInOut80)) { it } + fadeIn(tween(200)),
        exit = slideOutVertically(tween(200, easing = RsSineInOut80)) { it } + fadeOut(tween(150)),
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .navigationBarsPadding()
            .padding(horizontal = 24.dp, vertical = 12.dp),
    ) {
        FrostedFloatingPillBar(
            backdropLayer = trashBackdropLayer,
            offsetFromLayer = selectionBarOrigin - trashLayerOrigin,
            modifier = Modifier
                .fillMaxWidth()
                .onGloballyPositioned { selectionBarOrigin = it.positionInRoot() },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BottomBarAction(
                    painter = painterResource(CoreUiR.drawable.ic_rs_trash),
                    label = "Delete permanently",
                    tint = RsDeleteRed,
                    onClick = { confirmDeleteSelected = true },
                    enabled = !operationBusy,
                )
            }
        }
    }
    }
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

@Composable
internal fun TrashRowItem(
    row: TrashUiRow,
    selected: Boolean,
    selectionMode: Boolean,
    onRestore: (String, TrashKind) -> Unit,
    onDetails: (() -> Unit)? = null,
    onDelete: () -> Unit,
    enabled: Boolean = true,
    showDivider: Boolean = true,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    if (confirmDelete) {
        RsBottomDialog(
            title = "Delete permanently?",
            onDismissRequest = { confirmDelete = false },
            confirmLabel = "Delete permanently",
            isDestructive = true,
            onConfirm = { confirmDelete = false; onDelete() },
        ) {
            Text(
                "Permanently delete “${row.label}”? This can't be undone.",
                color = LibraryMutedText,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
    val trashRowBg by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.primaryContainer else androidx.compose.ui.graphics.Color.Transparent,
        animationSpec = tween(180),
        label = "trashRowSelectedBg",
    )
    Column {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { if (selectionMode) this.selected = selected }
            .background(trashRowBg)
            .then(
                if (onLongClick != null) {
                    Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick)
                } else {
                    Modifier.clickable(onClick = onClick)
                },
            )
            // Matching top/bottom insets keep the divider gap symmetric while preserving action targets.
            .padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AnimatedVisibility(
            visible = selectionMode,
            enter = expandHorizontally(tween(240, easing = RsSineInOut80)) + fadeIn(tween(180)) + scaleIn(spring(dampingRatio = 0.72f, stiffness = 460f)),
            exit = shrinkHorizontally(tween(200, easing = RsSineInOut80)) + fadeOut(tween(140)) + scaleOut(tween(140)),
        ) {
            RsSelectionCircle(
                selected = selected,
                size = 22.dp,
                modifier = Modifier.padding(end = 2.dp),
            )
        }
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(LibraryElevatedSurface),
            contentAlignment = Alignment.Center,
        ) {
            if (row.kind != TrashKind.FOLDER && row.thumbnailUri != null) {
                AsyncImage(
                    model = row.thumbnailUri,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    alpha = 0.85f,
                    modifier = Modifier.fillMaxSize(),
                )
            } else if (row.kind == TrashKind.FOLDER) {
                Icon(
                    painter = painterResource(CoreUiR.drawable.ic_rs_folder),
                    contentDescription = null,
                    modifier = Modifier.size(24.dp),
                )
            } else {
                Icon(
                    Icons.Filled.Description,
                    contentDescription = null,
                    modifier = Modifier.size(24.dp),
                )
            }
        }
        Column(modifier = Modifier.weight(1f).padding(top = 2.dp)) {
            Text(row.label, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else LibraryText)
            Text(row.deletedTimeLine, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else LibraryMutedText)
        }
        AnimatedVisibility(
            visible = !selectionMode,
            enter = fadeIn(tween(180, easing = RsSineInOut80)) + scaleIn(initialScale = 0.85f, animationSpec = tween(180)),
            exit = fadeOut(tween(140)) + scaleOut(targetScale = 0.85f, animationSpec = tween(140)),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RsTooltipIconButton(
                    tooltip = "Restore",
                    onClick = { onRestore(row.id, row.kind) },
                    enabled = enabled,
                ) {
                    Icon(
                        painter = painterResource(CoreUiR.drawable.ic_rs_restore),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp),
                    )
                }
                var anchorBounds by remember { mutableStateOf(Rect.Zero) }
                Box(modifier = Modifier.onGloballyPositioned { anchorBounds = it.boundsInRoot() }) {
                    RsTooltipIconButton(
                        tooltip = "More options",
                        onClick = { menuExpanded = true },
                        enabled = enabled,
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
                        items = buildList {
                            if (onDetails != null) {
                                add(
                                    FrostedMenuItem(
                                        label = "Details",
                                        onClick = onDetails,
                                    ),
                                )
                            }
                            add(
                                FrostedMenuItem(
                                    label = "Delete permanently",
                                    isDestructive = true,
                                    onClick = { confirmDelete = true },
                                ),
                            )
                        },
                    )
                }
            }
        }
    }
    if (showDivider) {
        HorizontalDivider(Modifier.padding(horizontal = 16.dp), thickness = 0.5.dp, color = LibraryOutline)
    }
    }
}
