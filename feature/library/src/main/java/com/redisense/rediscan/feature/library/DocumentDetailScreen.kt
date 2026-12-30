package com.redisense.rediscan.feature.library

import android.net.Uri
import android.os.Build
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.LazyGridItemScope
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import kotlinx.coroutines.flow.first
import kotlin.math.roundToInt
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import com.redisense.rediscan.core.ui.FrostedDropdownMenu
import com.redisense.rediscan.core.ui.FrostedFloatingPillBar
import com.redisense.rediscan.core.ui.FrostedGlassSurface
import com.redisense.rediscan.core.ui.FrostedMenuItem
import com.redisense.rediscan.core.ui.RsCollapsingScaffold
import com.redisense.rediscan.core.ui.RsSelectionCircle
import com.redisense.rediscan.core.ui.RsSineInOut80
import com.redisense.rediscan.core.ui.RsSineInOut90
import com.redisense.rediscan.core.ui.RsTokens
import com.redisense.rediscan.core.ui.RsTooltipBox
import com.redisense.rediscan.core.ui.RsTooltipIconButton
import com.redisense.rediscan.core.ui.R as CoreUiR
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.activity.compose.BackHandler
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.redisense.rediscan.core.data.NormalizedRect
import com.redisense.rediscan.core.data.SignaturePlacementEntity
import com.redisense.rediscan.core.imaging.SignatureCompositor
import kotlinx.coroutines.flow.Flow

private const val MIN_GRID_COLUMNS = 2
private const val DEFAULT_GRID_COLUMNS = 2
private const val MAX_GRID_COLUMNS = 4
private val CELL_SIZE = 84.dp
private val DesignAccent = Color(0xFF22CDE5)

private enum class DocumentHeaderMode { NORMAL, SELECTION, REORDER }

private fun formatPageDateAndSize(addedAtMillis: Long?, sizeBytes: Long, compact: Boolean): String {
    val sizeText = if (sizeBytes > 0L) formatSize(sizeBytes) else ""
    val dateText = addedAtMillis?.let {
        SimpleDateFormat("MMM-dd", Locale.getDefault()).format(Date(it))
    } ?: ""
    return when {
        dateText.isNotEmpty() && sizeText.isNotEmpty() -> if (compact) dateText else "$dateText, $sizeText"
        dateText.isNotEmpty() -> dateText
        else -> sizeText
    }
}

// Mirrors app module's RediScanColors.DarkAmber/LightAmber — duplicated, not shared, since
// feature/library can't depend on the app module (see LibraryRowItem.kt's same note).
private val DarkAmberColor = Color(0xFFEBA941)
private val LightAmberColor = Color(0xFFA36000)

@Composable
private fun conflictAmberColor(): Color = if (isSystemInDarkTheme()) DarkAmberColor else LightAmberColor

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocumentDetailScreen(
    onNavigateToCapture: (documentId: String) -> Unit,
    onExportRequested: (documentId: String, pageIds: List<String>?) -> Unit,
    onExportImageRequested: (pageIds: List<String>, format: String) -> Unit,
    onAddSignature: (pageId: String) -> Unit,
    onEditPlacement: (pageId: String, placementId: String) -> Unit,
    onNavigateBack: () -> Unit = {},
    onNavigateToDocument: (String) -> Unit = {},
    onNavigateToFolder: (String?) -> Unit = {},
    initialOpenPageId: String? = null,
    initialSearchQuery: String? = null,
    isDualPane: Boolean = false,
    modifier: Modifier = Modifier,
    viewModel: DocumentDetailViewModel = hiltViewModel(),
) {
    val pagesState by viewModel.pages.collectAsStateWithLifecycle()
    val pages = pagesState.orEmpty()
    val isLoadingPages = pagesState == null
    val document by viewModel.document.collectAsStateWithLifecycle()
    val documentName by viewModel.documentName.collectAsStateWithLifecycle()
    val headerStats by viewModel.headerStats.collectAsStateWithLifecycle()

    // Dual-pane auto-close: once loaded, if the open document is deleted (trashed) or purged
    // from the left pane or via remote sync, close this detail pane back to the placeholder.
    var hasLoadedDocument by remember(viewModel.documentId) { mutableStateOf(false) }
    var autoClosedDocument by remember(viewModel.documentId) { mutableStateOf(false) }
    LaunchedEffect(document) {
        val doc = document
        if (doc != null && !doc.deleted) {
            hasLoadedDocument = true
        } else if (hasLoadedDocument && !autoClosedDocument && (doc == null || doc.deleted)) {
            autoClosedDocument = true
            onNavigateBack()
        }
    }
    val selectedIds by viewModel.selectedIds.collectAsStateWithLifecycle()
    val selectionMode by viewModel.selectionMode.collectAsStateWithLifecycle()
    val conflictCards by viewModel.conflictCards.collectAsStateWithLifecycle()
    val pendingPageCount by viewModel.pendingPageCount.collectAsStateWithLifecycle()
    val newPageIds by viewModel.newPageIds.collectAsStateWithLifecycle()

    BackHandler(enabled = selectionMode) { viewModel.clearSelection() }

    val haptic = LocalHapticFeedback.current
    var reorderMode by remember { mutableStateOf(false) }
    BackHandler(enabled = reorderMode) { reorderMode = false }
    var draggedId by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableStateOf(Offset.Zero) }
    var directDragPointer by remember { mutableStateOf<Offset?>(null) }
    var directDragGrabOffset by remember { mutableStateOf(Offset.Zero) }
    var orderedPages by remember { mutableStateOf(pages) }
    // rememberSaveable, not remember — this screen gets disposed while the Signature routes are
    // on top of it (they're separate nav destinations), so plain remember would reset to null on
    // the way back and land on the grid instead of reopening the page the user was just signing.
    var previewPageId by rememberSaveable { mutableStateOf<String?>(null) }
    // Same lifecycle reasoning as previewPageId above — carries the term across the Signature
    // routes' dispose/recompose so the highlight survives a "back" from there, not just the
    // initial open.
    var previewSearchQuery by rememberSaveable { mutableStateOf<String?>(null) }
    // Search's per-page results (SearchScreen.onNavigateToPage) hand a specific pageId across
    // nav — open straight into its full-screen viewer instead of landing on the grid. Keyed on
    // the id itself (not Unit) so navigating here again for a DIFFERENT search hit while this
    // screen instance is still alive (rare, but nav can reuse the back-stack entry) re-fires.
    LaunchedEffect(previewPageId) {
        previewPageId?.let(viewModel::markPageViewed)
    }
    LaunchedEffect(initialOpenPageId, initialSearchQuery) {
        if (initialOpenPageId != null) previewPageId = initialOpenPageId
        previewSearchQuery = initialSearchQuery
    }
    // The user never navigated to the grid themselves in this entry path — closing the preview
    // should return them straight to Search, not surface a grid screen they never asked to see.
    val cameFromSearch = rememberSaveable { initialOpenPageId != null }
    var showFolderPicker by remember { mutableStateOf(false) }
    var showCopyFolderPicker by remember { mutableStateOf(false) }
    var completionBanner by remember { mutableStateOf<Triple<String, String?, String?>?>(null) }

    // Flow updates from our own reorderPages() write land here too — only
    // resync from upstream while nothing is actively being dragged, or a
    // mid-drag snap-back would fight the user's finger.
    var hasLoadedPages by remember { mutableStateOf(false) }
    LaunchedEffect(pages) {
        if (draggedId == null) orderedPages = pages
        if (pages.isNotEmpty()) hasLoadedPages = true
    }

    // Measure both strides: page cells are taller than they are wide, and the grid also has
    // content padding. Moving across a row inserts the page rather than exchanging endpoints.
    var reorderCellSize by remember { mutableStateOf(IntSize.Zero) }
    val gridContext = androidx.compose.ui.platform.LocalContext.current
    val uiPrefs = remember(gridContext) {
        gridContext.getSharedPreferences("rediscan_ui_prefs", android.content.Context.MODE_PRIVATE)
    }
    val isWideGrid = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= 720
    val gridPrefKey = if (isWideGrid) "doc_grid_columns_wide" else "doc_grid_columns_compact"
    val defaultGridColumns = if (isWideGrid) 4 else DEFAULT_GRID_COLUMNS
    var gridColumns by remember(gridPrefKey) {
        mutableIntStateOf(
            uiPrefs.getInt(gridPrefKey, defaultGridColumns).coerceIn(MIN_GRID_COLUMNS, MAX_GRID_COLUMNS),
        )
    }
    var showRenameDialog by remember { mutableStateOf(false) }
    val pageCardBounds = remember { mutableStateMapOf<String, Rect>() }
    val screenBackdropLayer = rememberGraphicsLayer()
    var screenLayerOrigin by remember { mutableStateOf(Offset.Zero) }
    var selectionBarOrigin by remember { mutableStateOf(Offset.Zero) }

    val headerMode = when {
        selectionMode -> DocumentHeaderMode.SELECTION
        reorderMode -> DocumentHeaderMode.REORDER
        else -> DocumentHeaderMode.NORMAL
    }

    Box(modifier = modifier.fillMaxSize().background(if (cameFromSearch) Color.Black else RsTokens.OledBlack)) {
        if (cameFromSearch) {
            BackHandler(enabled = !hasLoadedPages) { onNavigateBack() }
        } else {
        RsCollapsingScaffold(
            title = when (headerMode) {
                DocumentHeaderMode.SELECTION -> "${selectedIds.size} selected"
                DocumentHeaderMode.REORDER -> "Reorder pages"
                DocumentHeaderMode.NORMAL -> documentName.ifBlank { "Document" }
            },
            subtitle = if (headerMode == DocumentHeaderMode.NORMAL) headerStats.ifBlank { null } else null,
            expanded = headerMode != DocumentHeaderMode.REORDER,
            modifier = Modifier
                .onGloballyPositioned { screenLayerOrigin = it.positionInRoot() }
                .drawWithContent {
                    if (selectionMode) {
                        screenBackdropLayer.record { this@drawWithContent.drawContent() }
                        drawLayer(screenBackdropLayer)
                    } else {
                        drawContent()
                    }
                },
            navigationIcon = {
                when (headerMode) {
                    DocumentHeaderMode.SELECTION -> RsSelectionCircle(
                        selected = selectedIds.size == pages.size && pages.isNotEmpty(),
                        size = 22.dp,
                        modifier = Modifier.padding(start = 12.dp, end = 8.dp),
                    )
                    DocumentHeaderMode.REORDER -> RsTooltipIconButton(
                        tooltip = "Cancel reorder",
                        onClick = { reorderMode = false },
                    ) {
                        Icon(
                            painter = painterResource(CoreUiR.drawable.ic_rs_close),
                            contentDescription = null,
                            tint = RsTokens.TextPrimary,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    DocumentHeaderMode.NORMAL -> RsTooltipIconButton(
                        tooltip = "Back",
                        onClick = onNavigateBack,
                    ) {
                        Icon(
                            painter = painterResource(CoreUiR.drawable.ic_rs_back),
                            contentDescription = null,
                            tint = RsTokens.TextPrimary,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            },
            compactTitleContent = when (headerMode) {
                DocumentHeaderMode.SELECTION -> {
                    {
                        Text(
                            "${selectedIds.size} selected",
                            fontFamily = RsTokens.SecFontFamily,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 20.sp,
                            color = RsTokens.TextPrimary,
                        )
                    }
                }
                DocumentHeaderMode.REORDER -> {
                    {
                        Text(
                            "Reorder pages",
                            fontFamily = RsTokens.SecFontFamily,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 20.sp,
                            color = RsTokens.TextPrimary,
                        )
                    }
                }
                DocumentHeaderMode.NORMAL -> null
            },
            actions = {
                when (headerMode) {
                    DocumentHeaderMode.SELECTION -> {
                        TextButton(onClick = viewModel::clearSelection) {
                            Text(
                                "Cancel",
                                fontFamily = RsTokens.SecFontFamily,
                                fontWeight = FontWeight.SemiBold,
                                color = RsTokens.PrimaryBlueHigh,
                            )
                        }
                    }
                    DocumentHeaderMode.REORDER -> {
                        TextButton(onClick = { reorderMode = false }) {
                            Text(
                                "Done",
                                fontFamily = RsTokens.SecFontFamily,
                                fontWeight = FontWeight.SemiBold,
                                color = RsTokens.PrimaryBlueHigh,
                            )
                        }
                    }
                    DocumentHeaderMode.NORMAL -> {
                        RsTooltipIconButton(
                            tooltip = "Rename document",
                            onClick = { showRenameDialog = true },
                        ) {
                            Icon(
                                painter = painterResource(CoreUiR.drawable.ic_rs_rename),
                                contentDescription = null,
                                tint = RsTokens.TextPrimary,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        if (pages.isNotEmpty()) {
                            RsTooltipIconButton(
                                tooltip = "Reorder pages",
                                onClick = { reorderMode = true },
                            ) {
                                Icon(
                                    painter = painterResource(CoreUiR.drawable.ic_rs_reorder),
                                    contentDescription = null,
                                    tint = RsTokens.TextPrimary,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                        }
                        RsTooltipIconButton(
                            tooltip = "Export PDF",
                            onClick = { onExportRequested(viewModel.documentId, null) },
                        ) {
                            Icon(
                                painter = painterResource(CoreUiR.drawable.ic_rs_pdf),
                                contentDescription = null,
                                tint = RsTokens.TextPrimary,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                }
            },
            floatingActionButton = {
                AnimatedVisibility(
                    visible = !selectionMode && !reorderMode,
                    enter = scaleIn(spring(dampingRatio = 0.75f, stiffness = 420f)) + fadeIn(tween(180)),
                    exit = scaleOut(tween(140)) + fadeOut(tween(120)),
                ) {
                    RsTooltipBox(tooltip = "Add pages") { onLongClick ->
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = RsTokens.PrimaryBlue,
                            contentColor = Color.White,
                            shadowElevation = 6.dp,
                            modifier = Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .combinedClickable(
                                    onClick = { onNavigateToCapture(viewModel.documentId) },
                                    onLongClick = onLongClick,
                                ),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Icon(Icons.Filled.Add, contentDescription = null)
                                Text("Add pages", fontFamily = RsTokens.SecFontFamily, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            },
        ) {
        if (showRenameDialog) {
            TextInputDialog(
                title = "Rename",
                initialValue = documentName,
                confirmLabel = "Rename",
                onConfirm = { newName -> viewModel.renameDocument(newName); showRenameDialog = false },
                onDismiss = { showRenameDialog = false },
            )
        }
        Column(modifier = Modifier.fillMaxSize()) {
            if (pendingPageCount > 0) {
                DocumentPageProcessingBanner(pendingPageCount)
            }
            for (card in conflictCards) {
                ConflictCard(
                    card = card,
                    onResolve = { resolution -> viewModel.resolveConflict(card.copyId, card.winnerId, resolution) },
                    onUndo = { viewModel.undoResolution(card.copyId) },
                )
            }

        if (isLoadingPages) {
            Box(modifier = Modifier.fillMaxSize().weight(1f))
        } else if (pages.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize().weight(1f), contentAlignment = Alignment.Center) {
                Text(
                    "No pages yet",
                    style = MaterialTheme.typography.bodyLarge,
                    color = canvasForeground(MaterialTheme.colorScheme.onSurfaceVariant),
                )
            }
        } else {
            val currentColumns by rememberUpdatedState(gridColumns)
            val gridState = rememberLazyGridState()
            var batchAutoScrolled by rememberSaveable(viewModel.documentId) { mutableStateOf(false) }
            var lastAutoScrolledFirstId by rememberSaveable(viewModel.documentId) { mutableStateOf<String?>(null) }
            var pendingScrollTargetIndex by rememberSaveable(viewModel.documentId) { mutableIntStateOf(-1) }
            var pendingScrollNonce by rememberSaveable(viewModel.documentId) { mutableIntStateOf(0) }
            var previousPageCount by rememberSaveable(viewModel.documentId) { mutableIntStateOf(0) }
            val firstPendingIdx = pages.indexOfFirst { it.isPending }
            val firstNewIdx = pages.indexOfFirst { !it.isPending && it.id in newPageIds }
            val hasPreExistingPages = pages.any { !it.isPending && it.id !in newPageIds }
            LaunchedEffect(pages.size, firstPendingIdx, firstNewIdx, hasPreExistingPages, initialOpenPageId) {
                if (initialOpenPageId != null || draggedId != null || pages.isEmpty()) return@LaunchedEffect
                val grewWhileOpen = previousPageCount > 0 && pages.size > previousPageCount
                if (firstPendingIdx >= 0) {
                    if (!batchAutoScrolled) {
                        batchAutoScrolled = true
                        lastAutoScrolledFirstId = pages[firstPendingIdx].id
                        // Only auto-scroll when appending to an existing document; opening a brand-new
                        // PDF/import doc mid-processing stays at page 1.
                        if (firstPendingIdx > 0 && (hasPreExistingPages || grewWhileOpen)) {
                            pendingScrollTargetIndex = firstPendingIdx
                            pendingScrollNonce++
                        }
                    }
                } else if (batchAutoScrolled) {
                    // Pending batch just finished — record its first committed page ID and do NOT scroll again.
                    if (firstNewIdx >= 0) {
                        lastAutoScrolledFirstId = pages[firstNewIdx].id
                    }
                    batchAutoScrolled = false
                } else if (firstNewIdx >= 0) {
                    val firstNewId = pages[firstNewIdx].id
                    if ((hasPreExistingPages || grewWhileOpen) && firstNewId != lastAutoScrolledFirstId) {
                        lastAutoScrolledFirstId = firstNewId
                        if (firstNewIdx > 0) {
                            pendingScrollTargetIndex = firstNewIdx
                            pendingScrollNonce++
                        }
                    }
                }
                previousPageCount = pages.size
            }
            // Dedicated scroll effect keyed ONLY on pendingScrollNonce so per-page progress
            // ticks or earlier placeholders finishing never cancel or re-trigger the scroll.
            LaunchedEffect(pendingScrollNonce) {
                val targetIndex = pendingScrollTargetIndex
                if (pendingScrollNonce == 0 || targetIndex < 0) return@LaunchedEffect
                snapshotFlow { gridState.layoutInfo.totalItemsCount }.first { it > targetIndex }
                gridState.animateScrollToItem(targetIndex)
            }
            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Fixed(gridColumns),
                modifier = Modifier
                    .fillMaxSize()
                    .weight(1f)
                    .longPressSelectOrReorder(
                        gridState = gridState,
                        orderedIds = { orderedPages.filterNot { it.isPending }.map { it.id } },
                        currentSelection = { selectedIds },
                        onSelectionChange = viewModel::setSelectedIds,
                        onReorderStart = { pageId, pointerOffset, grabOffset ->
                            draggedId = pageId
                            dragOffset = Offset.Zero
                            directDragPointer = pointerOffset
                            directDragGrabOffset = grabOffset
                        },
                        onReorderMove = { pageId, pointerOffset, targetIndex ->
                            directDragPointer = pointerOffset
                            val committedCount = orderedPages.count { !it.isPending }
                            val currentIndex = orderedPages.indexOfFirst { it.id == pageId }
                            if (currentIndex < 0 || targetIndex == null || targetIndex >= committedCount || targetIndex == currentIndex) {
                                false
                            } else {
                                val firstIdx = gridState.firstVisibleItemIndex
                                val firstOff = gridState.firstVisibleItemScrollOffset
                                orderedPages = orderedPages.movePageToIndex(currentIndex, targetIndex)
                                if (currentIndex == firstIdx || targetIndex == firstIdx) {
                                    gridState.requestScrollToItem(firstIdx, firstOff)
                                }
                                true
                            }
                        },
                        onReorderEnd = { pageId, initialIndex, everMovedSlot, wasInSelectionMode ->
                            val finalIndex = orderedPages.indexOfFirst { it.id == pageId }
                            val outcome = resolveDirectReorderOutcome(
                                wasInSelectionMode = wasInSelectionMode,
                                initialIndex = initialIndex,
                                finalIndex = finalIndex,
                                everMovedSlot = everMovedSlot,
                            )
                            if (outcome.commitReorder) {
                                viewModel.commitReorder(orderedPages.filterNot { it.isPending }.map { it.id })
                            }
                            if (outcome.clearSelection) {
                                viewModel.clearSelection()
                            }
                            draggedId = null
                            dragOffset = Offset.Zero
                            directDragPointer = null
                            directDragGrabOffset = Offset.Zero
                        },
                        enabled = !reorderMode,
                    )
                    .pointerInput(reorderMode) {
                        if (reorderMode) return@pointerInput
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            var zoomAccum = 1f
                            do {
                                val event = awaitPointerEvent()
                                val pressedCount = event.changes.count { it.pressed }
                                if (pressedCount >= 2) {
                                    val zoom = event.calculateZoom()
                                    if (zoom != 1f) {
                                        zoomAccum *= zoom
                                        event.changes.forEach { it.consume() }
                                        if (zoomAccum >= 1.24f && currentColumns > MIN_GRID_COLUMNS) {
                                            val next = (currentColumns - 1).coerceAtLeast(MIN_GRID_COLUMNS)
                                            gridColumns = next
                                            uiPrefs.edit().putInt(gridPrefKey, next).apply()
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            zoomAccum = 1f
                                        } else if (zoomAccum <= 0.80f && currentColumns < MAX_GRID_COLUMNS) {
                                            val next = (currentColumns + 1).coerceAtMost(MAX_GRID_COLUMNS)
                                            gridColumns = next
                                            uiPrefs.edit().putInt(gridPrefKey, next).apply()
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            zoomAccum = 1f
                                        }
                                    }
                                }
                            } while (event.changes.any { it.pressed })
                        }
                    },
                contentPadding = PaddingValues(start = 8.dp, top = 8.dp, end = 8.dp, bottom = 104.dp),
            ) {
                itemsIndexed(orderedPages, key = { _, it -> it.id }) { index, page ->
                    val isDragging = page.id == draggedId
                    PageCell(
                        modifier = pageReorderPlacementAnimation(isDragging),
                        page = page,
                        pageNumber = index + 1,
                        gridColumns = gridColumns,
                        isNew = page.id in newPageIds,
                        selected = page.id in selectedIds,
                        selectionMode = selectionMode,
                        reorderMode = reorderMode,
                        isDragging = isDragging,
                        dragOffsetProvider = {
                            if (!isDragging) {
                                Offset.Zero
                            } else {
                                val pointer = directDragPointer
                                if (pointer != null) {
                                    val slotTopLeft = gridState.itemVisualTopLeft(page.id)
                                    if (slotTopLeft != null) {
                                        pointer - directDragGrabOffset - slotTopLeft
                                    } else {
                                        Offset.Zero
                                    }
                                } else {
                                    dragOffset
                                }
                            }
                        },
                        onCellSizeChanged = { reorderCellSize = it },
                        onBoundsChanged = { pageCardBounds[page.id] = it },
                        onClick = {
                            if (page.isPending) return@PageCell
                            if (selectionMode) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                viewModel.toggleSelected(page.id)
                            } else {
                                previewPageId = page.id
                            }
                        },
                        onLongClick = {
                            if (page.isPending) return@PageCell
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            viewModel.toggleSelected(page.id)
                        },
                        onDragStart = {
                            if (page.isPending) return@PageCell
                            draggedId = page.id
                            dragOffset = Offset.Zero
                        },
                        onDragEnd = {
                            viewModel.commitReorder(orderedPages.filterNot { it.isPending }.map { it.id })
                            draggedId = null
                            dragOffset = Offset.Zero
                        },
                        onDrag = { delta ->
                            if (page.isPending) return@PageCell
                            val committedCount = orderedPages.count { !it.isPending }
                            val currentIndex = orderedPages.indexOfFirst { it.id == page.id }
                            val drag = pageReorderDrag(currentIndex, committedCount, gridColumns, reorderCellSize, dragOffset + delta)
                            if (drag.index != currentIndex && drag.index < committedCount) {
                                val firstIdx = gridState.firstVisibleItemIndex
                                val firstOff = gridState.firstVisibleItemScrollOffset
                                orderedPages = orderedPages.movePageToIndex(currentIndex, drag.index)
                                if (currentIndex == firstIdx || drag.index == firstIdx) {
                                    gridState.requestScrollToItem(firstIdx, firstOff)
                                }
                            }
                            dragOffset = drag.offset
                        },
                    )
                }
            }
        }
        }
    }

    // Floating frosted-glass pill selection action bar.
    AnimatedVisibility(
        visible = selectionMode,
        enter = slideInVertically(tween(260, easing = RsSineInOut80)) { it } + fadeIn(tween(200)),
        exit = slideOutVertically(tween(200, easing = RsSineInOut80)) { it } + fadeOut(tween(150)),
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        FrostedFloatingPillBar(
            backdropLayer = screenBackdropLayer,
            offsetFromLayer = selectionBarOrigin - screenLayerOrigin,
            modifier = Modifier
                .fillMaxWidth()
                .onGloballyPositioned { selectionBarOrigin = it.positionInRoot() },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BottomBarAction(
                    painter = painterResource(CoreUiR.drawable.ic_rs_move),
                    label = "Move",
                    tint = Color(0xFFF3F3F6),
                    onClick = { showFolderPicker = true },
                )
                BottomBarAction(
                    painter = painterResource(CoreUiR.drawable.ic_rs_copy),
                    label = "Copy",
                    tint = Color(0xFFF3F3F6),
                    onClick = { showCopyFolderPicker = true },
                )
                var showFormatMenu by remember { mutableStateOf(false) }
                var exportAnchorBounds by remember { mutableStateOf(Rect.Zero) }
                Box(modifier = Modifier.onGloballyPositioned { exportAnchorBounds = it.boundsInRoot() }) {
                    BottomBarAction(
                        painter = painterResource(CoreUiR.drawable.ic_rs_share),
                        label = "Export",
                        tint = Color(0xFFF3F3F6),
                        onClick = { showFormatMenu = true },
                    )
                    FrostedDropdownMenu(
                        expanded = showFormatMenu,
                        onDismissRequest = { showFormatMenu = false },
                        anchorBoundsInRoot = exportAnchorBounds,
                        items = listOf(
                            FrostedMenuItem("PDF") { onExportRequested(viewModel.documentId, selectedIds.toList()) },
                            FrostedMenuItem("HEIC") { onExportImageRequested(selectedIds.toList(), "heic") },
                            FrostedMenuItem("JPEG") { onExportImageRequested(selectedIds.toList(), "jpg") },
                            FrostedMenuItem("PNG") { onExportImageRequested(selectedIds.toList(), "png") },
                        ),
                    )
                }
                BottomBarAction(
                    painter = painterResource(CoreUiR.drawable.ic_rs_trash),
                    label = "Delete",
                    onClick = viewModel::deleteSelected,
                    tint = RsDeleteRed,
                )
            }
        }
        }
        }

    previewPageId?.takeIf { hasLoadedPages }?.let { pageId ->
        val pageBusy by viewModel.pageBusy.collectAsStateWithLifecycle()
        val committedPages = orderedPages.filterNot { it.isPending }
        if (committedPages.isNotEmpty()) {
        PagePreviewPager(
            pages = committedPages,
            initialIndex = committedPages.indexOfFirst { it.id == pageId }.coerceAtLeast(0),
            resolveUri = viewModel::resolvePreviewUri,
            highlightQuery = previewSearchQuery,
            loadHighlights = viewModel::loadSearchHighlights,
            pageBusy = pageBusy,
            onRotate = viewModel::rotatePage,
            onExportImageRequested = onExportImageRequested,
            onExportPdfRequested = { pageIds -> onExportRequested(viewModel.documentId, pageIds) },
            observePlacements = viewModel::observePlacementsForPage,
            resolveSignatureUri = viewModel::resolveSignatureUri,
            resolveSignatureAspect = viewModel::resolveSignatureAspect,
            onAddSignature = onAddSignature,
            onEditPlacement = onEditPlacement,
            onDelete = viewModel::deletePage,
            resolveCardBounds = { id -> pageCardBounds[id] },
            isDualPane = isDualPane,
            directTransition = cameFromSearch,
            onDismiss = { if (cameFromSearch) onNavigateBack() else previewPageId = null },
        )
        }
    }

    if (showFolderPicker) {
        FolderPickerDialog(
            excludeFolderIds = emptySet(),
            showDocuments = true,
            excludeDocumentIds = setOf(viewModel.documentId), // moving a page back into the document it's already in is a no-op, not a real destination
            selectedCount = selectedIds.size,
            previewThumbnailUri = pages.firstOrNull { it.id in selectedIds }?.thumbnailUri,
            currentSourceDocumentId = viewModel.documentId,
            isCopy = false,
            onPicked = { destFolderId ->
                viewModel.movePagesToNewDocument(destFolderId)
                showFolderPicker = false
                completionBanner = Triple("Move completed.", null, destFolderId)
            },
            onDocumentPicked = { destDocId ->
                viewModel.movePagesToDocument(destDocId)
                showFolderPicker = false
                completionBanner = Triple("Move completed.", destDocId, null)
            },
            onDismiss = { showFolderPicker = false },
        )
    }

    if (showCopyFolderPicker) {
        FolderPickerDialog(
            excludeFolderIds = emptySet(),
            showDocuments = true,
            // unlike move, copying a page back into its own current document is a legitimate "duplicate this page" — not excluded
            confirmLabel = "Copy here",
            selectedCount = selectedIds.size,
            previewThumbnailUri = pages.firstOrNull { it.id in selectedIds }?.thumbnailUri,
            currentSourceDocumentId = viewModel.documentId,
            isCopy = true,
            onPicked = { destFolderId ->
                viewModel.copyPagesToNewDocument(destFolderId)
                showCopyFolderPicker = false
                completionBanner = Triple("Copy completed.", null, destFolderId)
            },
            onDocumentPicked = { destDocId ->
                viewModel.copyPagesToDocument(destDocId)
                showCopyFolderPicker = false
                completionBanner = Triple("Copy completed.", destDocId, null)
            },
            onDismiss = { showCopyFolderPicker = false },
        )
    }
    completionBanner?.let { (msg, destDocId, destFolderId) ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .padding(bottom = 16.dp),
            contentAlignment = Alignment.BottomCenter,
        ) {
            RsCompletionPill(
                message = msg,
                actionLabel = if (destDocId != null) "Show in document" else "Show in folder",
                onAction = {
                    if (destDocId != null) onNavigateToDocument(destDocId)
                    else onNavigateToFolder(destFolderId)
                },
                onDismiss = { completionBanner = null },
            )
        }
    }
}
}

@Composable
internal fun PagePreviewPager(
    pages: List<DocumentPageUiRow>,
    initialIndex: Int,
    resolveUri: suspend (String) -> Uri?,
    highlightQuery: String?,
    loadHighlights: suspend (pageId: String, query: String) -> List<NormalizedRect>,
    pageBusy: String?,
    onRotate: (String) -> Unit,
    onExportImageRequested: (pageIds: List<String>, format: String) -> Unit,
    onExportPdfRequested: (pageIds: List<String>) -> Unit,
    observePlacements: (pageId: String) -> Flow<List<SignaturePlacementEntity>>,
    resolveSignatureUri: suspend (signatureId: String) -> Uri?,
    resolveSignatureAspect: suspend (signatureId: String) -> Float,
    onAddSignature: (pageId: String) -> Unit,
    onEditPlacement: (pageId: String, placementId: String) -> Unit,
    onDelete: (pageId: String) -> Unit = {},
    resolveCardBounds: (String) -> Rect? = { null },
    isDualPane: Boolean = false,
    directTransition: Boolean = false,
    onDismiss: () -> Unit = {},
) {
    if (pages.isEmpty()) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    val pagerState = rememberPagerState(initialPage = initialIndex.coerceIn(0, pages.lastIndex)) { pages.size }
    LaunchedEffect(initialIndex) {
        val target = initialIndex.coerceIn(0, pages.lastIndex)
        if (pagerState.currentPage != target) {
            pagerState.scrollToPage(target)
        }
    }
    LaunchedEffect(pages.size) {
        if (pages.isNotEmpty() && pagerState.currentPage > pages.lastIndex) {
            pagerState.scrollToPage(pages.lastIndex)
        }
    }
    val currentPageId = pages[pagerState.currentPage.coerceIn(0, pages.lastIndex)].id
    // Stable page-keyed state is shared with handlers created during adjacent-page preloading.
    // Replacing a current-page state holder left those handlers writing into the old holder.
    val pageTransforms = remember { mutableStateMapOf<String, ViewerTransform>() }
    var controlsRevealedFor by remember { mutableStateOf<String?>(null) }
    var chromeHiddenByTap by remember { mutableStateOf(false) }
    val currentPageScale = pageTransforms[currentPageId]?.zoom ?: 1f
    val zoomed = currentPageScale > 1f
    val hideUi = (zoomed && controlsRevealedFor != currentPageId) || (!zoomed && chromeHiddenByTap)
    if (!isDualPane) {
        ViewerSystemBars(hidden = hideUi)
    }

    val scope = rememberCoroutineScope()
    val openProgress = remember { Animatable(if (directTransition) 1f else 0f) }
    var dismissing by remember { mutableStateOf(false) }
    var containerBounds by remember { mutableStateOf(Rect.Zero) }
    val viewerBackdropLayer = rememberGraphicsLayer()
    var viewerLayerOrigin by remember { mutableStateOf(Offset.Zero) }
    var previewBarOrigin by remember { mutableStateOf(Offset.Zero) }

    LaunchedEffect(Unit) {
        if (!directTransition) {
            openProgress.animateTo(1f, tween(280, easing = RsSineInOut90))
        }
    }

    BackHandler(enabled = !dismissing) {
        dismissing = true
        if (directTransition) {
            onDismiss()
        } else {
            scope.launch {
                openProgress.animateTo(0f, tween(220, easing = RsSineInOut90))
                onDismiss()
            }
        }
    }

    val originRect = resolveCardBounds(currentPageId)
    val startScaleX = if (originRect != null && containerBounds.width > 0f) {
        (originRect.width / containerBounds.width).coerceIn(0.15f, 1f)
    } else 0.88f
    val startScaleY = if (originRect != null && containerBounds.height > 0f) {
        (originRect.height / containerBounds.height).coerceIn(0.15f, 1f)
    } else 0.88f
    val startScale = maxOf(startScaleX, startScaleY)
    val startTx = if (originRect != null && containerBounds.width > 0f) {
        originRect.center.x - containerBounds.center.x
    } else 0f
    val startTy = if (originRect != null && containerBounds.height > 0f) {
        originRect.center.y - containerBounds.center.y
    } else 0f

    // No tap-to-dismiss — this screen only closes via the system back gesture/button
    // (BackHandler above), so a single-finger drag here is unambiguously a swipe, never a
    // dismiss gesture to disambiguate against.
    // Defer openProgress reads to draw/graphicsLayer phases so the open/close animation
    // runs at full display refresh rate (60/120Hz) with zero per-frame recomposition.
    Box(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { containerBounds = it.boundsInRoot() }
            .drawBehind { drawRect(Color.Black.copy(alpha = openProgress.value)) },
    ) {
        HorizontalPager(
            state = pagerState,
            key = { pages[it].id },
            beyondViewportPageCount = 1,
            userScrollEnabled = currentPageScale <= 1f && !dismissing,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val p = openProgress.value
                    val animScale = startScale + (1f - startScale) * p
                    scaleX = animScale
                    scaleY = animScale
                    translationX = startTx * (1f - p)
                    translationY = startTy * (1f - p)
                    alpha = (p * 3f).coerceIn(0f, 1f)
                    shape = RoundedCornerShape((10f * (1f - p)).dp)
                    clip = p < 0.99f
                }
                .onGloballyPositioned { viewerLayerOrigin = it.positionInRoot() }
                .drawWithContent {
                    if (!hideUi && !dismissing && openProgress.value >= 0.99f) {
                        viewerBackdropLayer.record { this@drawWithContent.drawContent() }
                        drawLayer(viewerBackdropLayer)
                    } else {
                        drawContent()
                    }
                },
        ) { index ->
            val pageId = pages[index].id
            // Re-keyed on thumbnailUri too — it changes whenever the page's blobHash changes
            // (rotate/re-encode), which pageId alone never does, so a stale full-res Uri would
            // otherwise keep rendering after a rotate.
            val uriState = produceState<Uri?>(initialValue = null, pageId, pages[index].thumbnailUri) { value = resolveUri(pageId) }
            val pageTransform = pageTransforms[pageId] ?: ViewerTransform(1f, Offset.Zero)
            val scale = pageTransform.zoom
            val offset = pageTransform.pan
            var viewportSize by remember(pageId) { mutableStateOf(IntSize.Zero) }
            var imageBoxSize by remember(pageId) { mutableStateOf(IntSize.Zero) }
            var zoomAnimJob by remember(pageId) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
            var singleTapJob by remember(pageId) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
            val boundedOffset = constrainViewerPan(
                imageBoxSize.width.toFloat(), imageBoxSize.height.toFloat(),
                viewportSize.width.toFloat(), viewportSize.height.toFloat(), scale, offset,
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .onSizeChanged { viewportSize = it }
                    .pointerInput(pageId) {
                        // Only pinch (2+ pointers) or panning while already zoomed in consumes
                        // the gesture — a plain single-finger drag at scale 1 passes through
                        // un-consumed so HorizontalPager's own swipe still gets it. A naive
                        // detectTransformGestures() reacts to single-finger pan too (zoom=1),
                        // which silently ate every swipe before this fix.
                        var lastTapTime = 0L
                        var lastTapPos = Offset.Zero
                        val doubleTapWindowMs = viewConfiguration.doubleTapTimeoutMillis.coerceAtMost(240L)
                        val doubleTapSlop = viewConfiguration.touchSlop * 4f
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            var tapCandidate = !down.isConsumed
                            var releasedAt = down.uptimeMillis
                            do {
                                val event = awaitPointerEvent()
                                if (event.changes.size > 1 || event.changes.any {
                                    it.isConsumed || (it.position - down.position).getDistance() > viewConfiguration.touchSlop
                                }) tapCandidate = false
                                releasedAt = event.changes.maxOf { it.uptimeMillis }
                                val current = pageTransforms[pageId] ?: ViewerTransform(1f, Offset.Zero)
                                applyViewerGesture(current, event,
                                    imageBoxSize, viewportSize)?.let { transform ->
                                    singleTapJob?.cancel()
                                    singleTapJob = null
                                    zoomAnimJob?.cancel()
                                    zoomAnimJob = null
                                    pageTransforms[pageId] = transform
                                    if (transform.zoom <= 1f || current.zoom <= 1f && transform.zoom > 1f) {
                                        controlsRevealedFor = null
                                    }
                                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                                }
                            } while (event.changes.any { it.pressed })
                            if (tapCandidate && releasedAt - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis) {
                                val isDoubleTap = lastTapTime > 0L &&
                                    (releasedAt - lastTapTime) <= doubleTapWindowMs &&
                                    (down.position - lastTapPos).getDistance() <= doubleTapSlop
                                if (isDoubleTap) {
                                    singleTapJob?.cancel()
                                    singleTapJob = null
                                    lastTapTime = 0L
                                    val start = pageTransforms[pageId] ?: ViewerTransform(1f, Offset.Zero)
                                    val zoomingIn = start.zoom <= 1.05f
                                    val target = doubleTapViewerTransform(start, down.position, imageBoxSize, viewportSize)
                                    if (zoomingIn) {
                                        // Hide UI cleanly once as zoom-in starts (no flash).
                                        controlsRevealedFor = null
                                        chromeHiddenByTap = true
                                    } else {
                                        // Keep/reveal UI smoothly while zooming out (no toggle flicker).
                                        controlsRevealedFor = pageId
                                        chromeHiddenByTap = false
                                    }
                                    zoomAnimJob?.cancel()
                                    zoomAnimJob = scope.launch {
                                        val anim = Animatable(0f)
                                        anim.animateTo(1f, tween(240, easing = RsSineInOut90)) {
                                            val f = value
                                            val z = start.zoom + (target.zoom - start.zoom) * f
                                            val px = start.pan.x + (target.pan.x - start.pan.x) * f
                                            val py = start.pan.y + (target.pan.y - start.pan.y) * f
                                            pageTransforms[pageId] = ViewerTransform(z, Offset(px, py))
                                        }
                                        pageTransforms[pageId] = target
                                        if (zoomingIn) {
                                            chromeHiddenByTap = false
                                        } else {
                                            controlsRevealedFor = null
                                        }
                                    }
                                } else {
                                    lastTapTime = releasedAt
                                    lastTapPos = down.position
                                    singleTapJob?.cancel()
                                    singleTapJob = scope.launch {
                                        kotlinx.coroutines.delay(doubleTapWindowMs)
                                        lastTapTime = 0L
                                        if ((pageTransforms[pageId]?.zoom ?: 1f) > 1.05f) {
                                            controlsRevealedFor = if (controlsRevealedFor == pageId) null else pageId
                                        } else {
                                            chromeHiddenByTap = !chromeHiddenByTap
                                        }
                                    }
                                }
                            }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                // Show this page's thumbnail while its full URI is resolving.
                key(pageId) {
                    val pageRow = pages[index]
                    // Modifier.aspectRatio wants width/height — NOT this codebase's usual height/width
                    // "aspect" convention (see SignatureCompositor/baseHeightPx), inverting this shrinks
                    // every non-square page into a tiny fitted image inside an oversized invisible box.
                    val pageAspect = if (pageRow.height > 0) pageRow.width.toFloat() / pageRow.height else 1f
                    // .aspectRatio, no fillMaxSize — same letterbox-fit trick as SignaturePlacementScreen:
                    // this Box ends up exactly the displayed image's rect, so placement overlays
                    // positioned from imageBoxSize land in the right spot regardless of screen aspect.
                    Box(
                        modifier = Modifier
                            .aspectRatio(pageAspect)
                            .onSizeChanged { imageBoxSize = it }
                            .graphicsLayer(scaleX = scale, scaleY = scale, translationX = boundedOffset.x, translationY = boundedOffset.y),
                    ) {
                        DetailPageImage(
                            uri = uriState.value,
                            sourceWidth = pageRow.width,
                            sourceHeight = pageRow.height,
                            imageSize = imageBoxSize,
                            viewportSize = viewportSize,
                            zoom = scale,
                            pan = boundedOffset,
                            active = index == pagerState.currentPage,
                            previewUri = pageRow.thumbnailUri,
                        )
                        if (imageBoxSize.width > 0) {
                            val placementsFlow = remember(pageId) { observePlacements(pageId) }
                            val placements by placementsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
                            for (placement in placements) {
                                key(placement.id) {
                                    SignatureOverlay(
                                        placement = placement,
                                        boxSize = imageBoxSize,
                                        resolveSignatureUri = resolveSignatureUri,
                                        resolveSignatureAspect = resolveSignatureAspect,
                                        onClick = { onEditPlacement(pageId, placement.id) },
                                    )
                                }
                            }
                            if (highlightQuery != null) {
                                val highlights by produceState(initialValue = emptyList(), pageId, highlightQuery) {
                                    value = loadHighlights(pageId, highlightQuery)
                                }
                                SearchHighlightOverlay(rects = highlights, boxSize = imageBoxSize)
                            }
                        }
                    }
                }
            }
        }
        AnimatedVisibility(
            visible = !hideUi && !dismissing,
            enter = fadeIn(tween(180, easing = RsSineInOut80)) + scaleIn(tween(180, easing = RsSineInOut80), initialScale = 0.92f),
            exit = fadeOut(tween(80, easing = RsSineInOut80)) + scaleOut(tween(80, easing = RsSineInOut80), targetScale = 0.94f),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = ((openProgress.value - 0.35f) / 0.65f).coerceIn(0f, 1f) },
            ) {
                Text(
                    "${pagerState.currentPage + 1}/${pages.size}",
                    color = Color.White,
                    fontFamily = RsTokens.SecFontFamily,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                        .padding(top = 16.dp)
                        .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                )

                val busy = pageBusy == currentPageId
                FrostedFloatingPillBar(
                    backdropLayer = viewerBackdropLayer,
                    offsetFromLayer = previewBarOrigin - viewerLayerOrigin,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(horizontal = 24.dp, vertical = 14.dp)
                        .fillMaxWidth()
                        .onGloballyPositioned { previewBarOrigin = it.positionInRoot() },
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (busy) {
                            CircularProgressIndicator(color = Color.White, modifier = Modifier.size(24.dp))
                        } else {
                            BottomBarAction(
                                painter = painterResource(CoreUiR.drawable.ic_rs_rotate_right),
                                label = "Rotate",
                                tint = Color.White,
                                onClick = { onRotate(currentPageId) },
                            )
                        }
                        var showFormatMenu by remember { mutableStateOf(false) }
                        var previewExportAnchor by remember { mutableStateOf(Rect.Zero) }
                        Box(modifier = Modifier.onGloballyPositioned { previewExportAnchor = it.boundsInRoot() }) {
                            BottomBarAction(
                                painter = painterResource(CoreUiR.drawable.ic_rs_share),
                                label = "Export",
                                tint = Color.White,
                                enabled = !busy,
                                onClick = { showFormatMenu = true },
                            )
                            FrostedDropdownMenu(
                                expanded = showFormatMenu,
                                onDismissRequest = { showFormatMenu = false },
                                anchorBoundsInRoot = previewExportAnchor,
                                items = listOf(
                                    FrostedMenuItem("PDF") { onExportPdfRequested(listOf(currentPageId)) },
                                    FrostedMenuItem("HEIC") { onExportImageRequested(listOf(currentPageId), "heic") },
                                    FrostedMenuItem("JPEG") { onExportImageRequested(listOf(currentPageId), "jpg") },
                                    FrostedMenuItem("PNG") { onExportImageRequested(listOf(currentPageId), "png") },
                                ),
                            )
                        }
                        BottomBarAction(
                            painter = painterResource(CoreUiR.drawable.ic_rs_signature),
                            label = "Signature",
                            tint = Color.White,
                            enabled = !busy,
                            onClick = { onAddSignature(currentPageId) },
                        )
                        BottomBarAction(
                            painter = painterResource(CoreUiR.drawable.ic_rs_trash),
                            label = "Delete",
                            tint = RsDeleteRed,
                            enabled = !busy,
                            onClick = { onDelete(currentPageId) },
                        )
                    }
                }
            }
        }
    }
}

/** Layered on top of the page image, positioned/rotated/scaled from the placement's normalized transform — same math as [SignatureCompositor], display-only (the underlying page image is never touched). */
@Composable
private fun BoxScope.SignatureOverlay(
    placement: SignaturePlacementEntity,
    boxSize: IntSize,
    resolveSignatureUri: suspend (signatureId: String) -> Uri?,
    resolveSignatureAspect: suspend (signatureId: String) -> Float,
    onClick: () -> Unit,
) {
    val uriState = produceState<Uri?>(initialValue = null, placement.signatureId) { value = resolveSignatureUri(placement.signatureId) }
    val aspectState = produceState(initialValue = 1f, placement.signatureId) { value = resolveSignatureAspect(placement.signatureId) }
    val uri = uriState.value ?: return
    val density = LocalDensity.current
    val baseWidthPx = boxSize.width * SignatureCompositor.BASE_WIDTH_FRACTION
    AsyncImage(
        model = uri,
        contentDescription = null,
        modifier = Modifier
            .align(Alignment.Center)
            .size(with(density) { baseWidthPx.toDp() }, with(density) { (baseWidthPx * aspectState.value).toDp() })
            .graphicsLayer {
                scaleX = placement.scale
                scaleY = placement.scale
                rotationZ = placement.rotationDegrees
                translationX = (placement.centerXNorm - 0.5f) * boxSize.width
                translationY = (placement.centerYNorm - 0.5f) * boxSize.height
            }
            .clickable(onClick = onClick),
    )
}

/** Search-result "found here" boxes — [rects] are normalized (0..1) against the page, scaled to [boxSize] (the displayed image's on-screen rect, same convention as [SignatureOverlay]). */
@Composable
private fun BoxScope.SearchHighlightOverlay(rects: List<NormalizedRect>, boxSize: IntSize) {
    if (rects.isEmpty()) return
    val fill = Color(0xFFFFE033).copy(alpha = 0.36f)
    val border = Color(0xFFFFB300).copy(alpha = 0.80f)
    Canvas(modifier = Modifier.matchParentSize()) {
        val padX = 1.5.dp.toPx()
        val padY = 0.5.dp.toPx()
        val strokeW = 0.75.dp.toPx()
        val corner = CornerRadius(3.dp.toPx())
        val maxW = boxSize.width.toFloat()
        val maxH = boxSize.height.toFloat()
        for (rect in rects) {
            val left = (rect.left * maxW - padX).coerceIn(0f, maxW)
            val top = (rect.top * maxH - padY).coerceIn(0f, maxH)
            val right = ((rect.left + rect.width) * maxW + padX).coerceIn(left, maxW)
            val bottom = ((rect.top + rect.height) * maxH + padY).coerceIn(top, maxH)
            val topLeft = Offset(left, top)
            val size = androidx.compose.ui.geometry.Size(right - left, bottom - top)
            drawRoundRect(color = fill, topLeft = topLeft, size = size, cornerRadius = corner)
            drawRoundRect(color = border, topLeft = topLeft, size = size, cornerRadius = corner, style = Stroke(width = strokeW))
        }
    }
}

/**
 * Inline expandable card, per the design file's mockup — not a modal. Collapsed: amber dot +
 * one-line summary. Expanded: side-by-side thumbnails + 3 resolution buttons. Resolved: a
 * confirmation line + Undo, sourced from the ViewModel's transient _resolvedConflicts cache
 * (see DocumentDetailViewModel — the underlying rows disappear from the live query the instant
 * they're soft-deleted/acknowledged, so this state has to be cached, not re-derived).
 */
@Composable
private fun ConflictCard(
    card: ConflictCardUiState,
    onResolve: (ConflictResolution) -> Unit,
    onUndo: () -> Unit,
) {
    var expanded by remember(card.copyId) { mutableStateOf(false) }
    val amber = conflictAmberColor()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(amber.copy(alpha = 0.12f))
            .padding(12.dp),
    ) {
        if (card.resolution != null) {
            Text(
                text = when (card.resolution) {
                    ConflictResolution.KEEP_THIS -> "Kept this device's version."
                    ConflictResolution.KEEP_OTHER -> "Kept the other device's version."
                    ConflictResolution.KEEP_BOTH -> "Kept both — added as page ${card.pageOrdinal} and ${card.pageOrdinal}a."
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = "Undo",
                style = MaterialTheme.typography.bodyMedium,
                textDecoration = TextDecoration.Underline,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 4.dp).clickable(onClick = onUndo),
            )
            return@Column
        }

        Row(
            modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(amber))
            Text(
                text = "Page ${card.pageOrdinal} · Conflicted copy — edited on two devices",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            Icon(
                if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                contentDescription = if (expanded) "Collapse" else "Expand",
            )
        }

        if (expanded) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ConflictThumb(uri = card.copyThumbnailUri, label = if (card.copyIsThisDevice) "This device · ${card.copyEditedAgo} ago" else "Other device · ${card.copyEditedAgo} ago", modifier = Modifier.weight(1f))
                ConflictThumb(uri = card.winnerThumbnailUri, label = if (card.winnerIsThisDevice) "This device · ${card.winnerEditedAgo} ago" else "Other device · ${card.winnerEditedAgo} ago", modifier = Modifier.weight(1f))
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(onClick = { onResolve(ConflictResolution.KEEP_THIS) }, colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = amber)) {
                    Text("Keep this")
                }
                OutlinedButton(onClick = { onResolve(ConflictResolution.KEEP_OTHER) }) { Text("Keep other") }
                OutlinedButton(onClick = { onResolve(ConflictResolution.KEEP_BOTH) }) { Text("Keep both") }
            }
        }
    }
}

@Composable
private fun ConflictThumb(uri: Uri?, label: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.72f)
                .clip(RoundedCornerShape(6.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            if (uri != null) {
                AsyncImage(model = uri, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
        }
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

internal fun LazyGridItemScope.pageReorderPlacementAnimation(isDragging: Boolean): Modifier =
    Modifier.animateItem(
        placementSpec = if (isDragging) null else spring(stiffness = Spring.StiffnessMediumLow),
        fadeInSpec = null,
        fadeOutSpec = null,
    )

@Composable
private fun PageCell(
    modifier: Modifier = Modifier,
    page: DocumentPageUiRow,
    pageNumber: Int,
    gridColumns: Int,
    isNew: Boolean = false,
    selected: Boolean,
    selectionMode: Boolean,
    reorderMode: Boolean,
    isDragging: Boolean,
    dragOffsetProvider: () -> Offset,
    onCellSizeChanged: (IntSize) -> Unit,
    onBoundsChanged: (Rect) -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onDragStart: () -> Unit,
    onDragEnd: () -> Unit,
    onDrag: (Offset) -> Unit,
) {
    // pointerInput(page.id) below never restarts across recompositions of this same cell (the
    // key doesn't change), so without this the gesture coroutine would keep calling whichever
    // callback instance existed at the FIRST composition.
    val currentOnClick by rememberUpdatedState(onClick)
    val currentOnLongClick by rememberUpdatedState(onLongClick)
    val currentOnDragStart by rememberUpdatedState(onDragStart)
    val currentOnDrag by rememberUpdatedState(onDrag)
    val currentOnDragEnd by rememberUpdatedState(onDragEnd)

    val selectionScale by animateFloatAsState(
        targetValue = when {
            isDragging -> 1.04f
            selected -> 0.94f
            else -> 1f
        },
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 420f),
        label = "pageSelectionScale",
    )
    val accent = MaterialTheme.colorScheme.primary
    val borderColor by animateColorAsState(
        targetValue = when {
            page.isPending -> Color.Transparent
            selected -> accent
            else -> Color.White.copy(alpha = 0.10f)
        },
        animationSpec = tween(180),
        label = "pageBorderColor",
    )
    val borderWidth by animateDpAsState(
        targetValue = if (selected && !page.isPending) 2.5.dp else 1.dp,
        animationSpec = tween(180),
        label = "pageBorderWidth",
    )
    val pendingOverlayAlpha by animateFloatAsState(
        targetValue = if (page.isPending) 1f else 0f,
        animationSpec = tween(340),
        label = "pendingOverlayAlpha",
    )
    var lastPreviewBitmap by remember(page.id) { mutableStateOf(page.previewBitmap) }
    if (page.previewBitmap != null && !page.previewBitmap.isRecycled) {
        lastPreviewBitmap = page.previewBitmap
    } else if (pendingOverlayAlpha <= 0.01f && !page.isPending) {
        lastPreviewBitmap = null
    }
    val activePreviewBitmap = lastPreviewBitmap?.takeUnless { it.isRecycled }

    val cardShape = RoundedCornerShape(10.dp)
    val thumbBackdropLayer = rememberGraphicsLayer()
    var footerOffset by remember { mutableStateOf(Offset.Zero) }
    val supportsBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val isCompact = gridColumns >= 4
    val metaLabel = remember(page.addedAtMillis, page.sizeBytes, page.isPending, page.isActivelyProcessing, page.processingProgress, isCompact) {
        when {
            page.isPending && page.isActivelyProcessing && page.processingProgress > 0f ->
                "Processing ${(page.processingProgress * 100f).roundToInt()}%"
            page.isPending && page.isActivelyProcessing -> "Processing…"
            page.isPending -> "Queued"
            else -> formatPageDateAndSize(page.addedAtMillis, page.sizeBytes, compact = isCompact)
        }
    }
    val pageNumText = remember(pageNumber) { "%02d".format(pageNumber) }
    val showNewAccent = isNew || page.isPending

    Box(
        modifier = modifier
            .onSizeChanged(onCellSizeChanged)
            .padding(if (gridColumns <= 2) 6.dp else 4.dp)
            .onGloballyPositioned { onBoundsChanged(it.boundsInRoot()) }
            .aspectRatio(0.72f)
            .graphicsLayer {
                val offset = dragOffsetProvider()
                translationX = offset.x
                translationY = offset.y
                scaleX = selectionScale
                scaleY = selectionScale
            }
            .zIndex(if (isDragging) 1f else 0f)
            .clip(cardShape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(borderWidth, borderColor, cardShape)
            // Outside reorder mode, long-press select + drag-to-reorder is handled at the grid
            // level in PointerEventPass.Initial (longPressSelectOrReorder) so release is consumed
            // before child clickable sees it. Inside reorder mode, each cell handles plain drag.
            .then(
                if (page.isPending) {
                    Modifier
                } else if (reorderMode) {
                    // Long-press anywhere on the card picks it up, while immediate vertical swipes
                    // scroll the LazyVerticalGrid normally (no accidental page drags while scrolling).
                    // The top-right drag handle below still allows instant drag with zero hold delay.
                    Modifier.pointerInput(page.id) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = { currentOnDragStart() },
                            onDragEnd = { currentOnDragEnd() },
                            onDragCancel = { currentOnDragEnd() },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                currentOnDrag(dragAmount)
                            },
                        )
                    }
                } else {
                    Modifier.clickable(onClick = { currentOnClick() })
                },
            ),
    ) {
        if (page.thumbnailUri != null) {
            AsyncImage(
                model = page.thumbnailUri,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithContent {
                        if (supportsBlur) {
                            thumbBackdropLayer.record { this@drawWithContent.drawContent() }
                            drawLayer(thumbBackdropLayer)
                        } else {
                            drawContent()
                        }
                    },
            )
        }

        // Blurred + darkened placeholder preview that smoothly fades out once the real thumbnail lands.
        if (page.isPending || pendingOverlayAlpha > 0.01f) {
            if (activePreviewBitmap != null) {
                Image(
                    bitmap = activePreviewBitmap.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = 1.08f
                            scaleY = 1.08f
                            alpha = pendingOverlayAlpha
                        }
                        .then(if (supportsBlur) Modifier.blur(12.dp) else Modifier),
                )
            }
            // Dark scrim prevents white document paper from blending into the white outline progress ring.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        if (activePreviewBitmap != null) {
                            Color(0xFF0C0D10).copy(alpha = 0.52f * pendingOverlayAlpha)
                        } else {
                            Color(0xFF1C1E23).copy(alpha = pendingOverlayAlpha)
                        },
                    ),
            )
        }

        // Frosted-glass bottom footer showing bordered page number + date added & size.
        FrostedGlassSurface(
            backdropLayer = if (page.thumbnailUri != null) thumbBackdropLayer else null,
            offsetFromLayer = footerOffset,
            shape = RectangleShape,
            blurRadius = 20.dp,
            darkTheme = true,
            tintColor = Color(0xFF1D1E22),
            tintAlphaOverride = 0.48f,
            strokeColor = Color.Transparent,
            backdropFillColor = Color(0xFF141518),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .clipToBounds()
                .onGloballyPositioned { footerOffset = it.positionInParent() },
        ) {
            // Subtle 1.dp luminous top hairline separating footer from page thumbnail.
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(Color.White.copy(alpha = 0.18f)),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        horizontal = when (gridColumns) {
                            2 -> 8.dp
                            3 -> 6.dp
                            else -> 5.dp
                        },
                        vertical = when (gridColumns) {
                            2 -> 7.dp
                            3 -> 5.dp
                            else -> 4.dp
                        },
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (gridColumns <= 2) 7.dp else 5.dp),
            ) {
                Box(
                    modifier = Modifier
                        .border(
                            1.dp,
                            if (showNewAccent) NewItemBadgeAccent else Color.White.copy(alpha = 0.72f),
                            RoundedCornerShape(4.dp),
                        )
                        .padding(
                            horizontal = if (gridColumns <= 2) 5.dp else 4.dp,
                            vertical = if (gridColumns <= 2) 2.dp else 1.dp,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = pageNumText,
                        color = if (showNewAccent) NewItemBadgeAccent else Color.White,
                        fontSize = when (gridColumns) {
                            2 -> 12.sp
                            3 -> 10.5.sp
                            else -> 9.5.sp
                        },
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                }
                if (metaLabel.isNotEmpty() || showNewAccent) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (metaLabel.isNotEmpty()) {
                            Text(
                                text = metaLabel,
                                color = Color(0xFFF3F3F6),
                                fontSize = when (gridColumns) {
                                    2 -> 12.5.sp
                                    3 -> 10.5.sp
                                    else -> 9.5.sp
                                },
                                fontWeight = FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                        }
                        if (isNew) {
                            Box(
                                modifier = Modifier
                                    .padding(start = 3.dp)
                                    .offset(y = (-4).dp)
                                    .size(6.dp)
                                    .background(NewItemBadgeAccent, CircleShape),
                            )
                        }
                    }
                }
            }
        }

        // Vertical shimmer + white perimeter outline progress ring (composed only while pending/fading).
        if (page.isPending || pendingOverlayAlpha > 0.01f) {
            PagePlaceholderOverlay(
                pageNumber = pageNumber,
                isActivelyProcessing = page.isActivelyProcessing,
                progress = page.processingProgress,
                overlayAlpha = pendingOverlayAlpha,
                modifier = Modifier.fillMaxSize(),
            )
        }

        // Reorder-mode drag handle: instant zero-delay drag when grabbed directly, while
        // swiping anywhere else on the card scrolls the grid smoothly.
        AnimatedVisibility(
            visible = reorderMode && !page.isPending,
            enter = fadeIn(tween(150)) + scaleIn(tween(150)),
            exit = fadeOut(tween(120)) + scaleOut(tween(120)),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(5.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF101115).copy(alpha = 0.72f))
                    .border(0.75.dp, Color.White.copy(alpha = 0.28f), CircleShape)
                    .pointerInput(page.id) {
                        detectDragGestures(
                            onDragStart = { currentOnDragStart() },
                            onDragEnd = { currentOnDragEnd() },
                            onDragCancel = { currentOnDragEnd() },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                currentOnDrag(dragAmount)
                            },
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.DragIndicator,
                    contentDescription = "Drag to reorder",
                    tint = Color.White.copy(alpha = 0.90f),
                    modifier = Modifier.size(16.dp),
                )
            }
        }

        // Animated circular selection badge.
        AnimatedVisibility(
            visible = selectionMode && !page.isPending,
            enter = scaleIn(spring(dampingRatio = 0.68f, stiffness = 460f)) + fadeIn(tween(150)),
            exit = scaleOut(tween(140)) + fadeOut(tween(120)),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(6.dp),
        ) {
            RsSelectionCircle(
                selected = selected,
                size = 22.dp,
                unselectedBg = Color.Black.copy(alpha = 0.42f),
                unselectedStroke = Color.White.copy(alpha = 0.85f),
            )
        }
    }
}

@Composable
private fun PagePlaceholderOverlay(
    pageNumber: Int,
    isActivelyProcessing: Boolean,
    progress: Float,
    overlayAlpha: Float,
    modifier: Modifier = Modifier,
) {
    val staggerMs = (pageNumber % 6) * 140
    val infiniteTransition = rememberInfiniteTransition(label = "pagePlaceholderTransition")
    val shimmerFraction by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1550, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart,
            initialStartOffset = StartOffset(staggerMs),
        ),
        label = "pageShimmer",
    )
    val indeterminatePhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1350, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
            initialStartOffset = StartOffset(staggerMs),
        ),
        label = "pageOutlineLoop",
    )
    val animatedProgress by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = tween(260),
        label = "pageOutlineProgress",
    )
    val trackPath = remember { Path() }
    val segmentPath = remember { Path() }
    val pathMeasure = remember { PathMeasure() }

    Box(modifier = modifier) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            if (w <= 4f || h <= 4f) return@Canvas

            // Vertical light shine sweeping top -> bottom.
            val bandHeight = h * 1.2f
            val bandTop = -bandHeight + shimmerFraction * (h + bandHeight * 1.15f)
            val peakAlpha = 0.22f * overlayAlpha
            drawRect(
                brush = Brush.verticalGradient(
                    0f to Color.Transparent,
                    0.32f to Color.White.copy(alpha = peakAlpha * 0.45f),
                    0.50f to Color.White.copy(alpha = peakAlpha),
                    0.68f to Color.White.copy(alpha = peakAlpha * 0.45f),
                    1f to Color.Transparent,
                    startY = bandTop,
                    endY = bandTop + bandHeight,
                ),
            )

            // Rounded-rect perimeter progress outline starting top-center clockwise.
            val strokePx = 2.dp.toPx()
            val inset = strokePx / 2f
            val cornerR = 10.dp.toPx().coerceAtMost(minOf(w, h) / 2f - inset).coerceAtLeast(1f)
            trackPath.reset()
            trackPath.moveTo(w / 2f, inset)
            trackPath.lineTo(w - cornerR - inset, inset)
            trackPath.arcTo(
                rect = Rect(w - 2f * cornerR - inset, inset, w - inset, inset + 2f * cornerR),
                startAngleDegrees = -90f,
                sweepAngleDegrees = 90f,
                forceMoveTo = false,
            )
            trackPath.lineTo(w - inset, h - cornerR - inset)
            trackPath.arcTo(
                rect = Rect(w - 2f * cornerR - inset, h - 2f * cornerR - inset, w - inset, h - inset),
                startAngleDegrees = 0f,
                sweepAngleDegrees = 90f,
                forceMoveTo = false,
            )
            trackPath.lineTo(cornerR + inset, h - inset)
            trackPath.arcTo(
                rect = Rect(inset, h - 2f * cornerR - inset, inset + 2f * cornerR, h - inset),
                startAngleDegrees = 90f,
                sweepAngleDegrees = 90f,
                forceMoveTo = false,
            )
            trackPath.lineTo(inset, cornerR + inset)
            trackPath.arcTo(
                rect = Rect(inset, inset, inset + 2f * cornerR, inset + 2f * cornerR),
                startAngleDegrees = 180f,
                sweepAngleDegrees = 90f,
                forceMoveTo = false,
            )
            trackPath.close()

            drawPath(
                path = trackPath,
                color = Color.White.copy(alpha = 0.20f * overlayAlpha),
                style = Stroke(width = strokePx),
            )

            pathMeasure.setPath(trackPath, forceClosed = true)
            val len = pathMeasure.length
            if (len > 0f) {
                segmentPath.reset()
                if (isActivelyProcessing && animatedProgress > 0f) {
                    pathMeasure.getSegment(
                        startDistance = 0f,
                        stopDistance = len * animatedProgress,
                        destination = segmentPath,
                        startWithMoveTo = true,
                    )
                } else {
                    val arcLen = len * 0.24f
                    val start = len * indeterminatePhase
                    val end = start + arcLen
                    if (end <= len) {
                        pathMeasure.getSegment(start, end, segmentPath, startWithMoveTo = true)
                    } else {
                        pathMeasure.getSegment(start, len, segmentPath, startWithMoveTo = true)
                        pathMeasure.getSegment(0f, end - len, segmentPath, startWithMoveTo = true)
                    }
                }
                drawPath(
                    path = segmentPath,
                    color = Color.White.copy(alpha = overlayAlpha),
                    style = Stroke(width = strokePx * 1.1f, cap = StrokeCap.Round),
                )
            }
        }

        // Compact top-right status pill ("Queued" / "42%").
        val pillText = if (isActivelyProcessing && animatedProgress > 0f) {
            "${(animatedProgress * 100f).roundToInt()}%"
        } else if (isActivelyProcessing) {
            "Saving…"
        } else {
            "Queued"
        }
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(6.dp)
                .graphicsLayer { alpha = overlayAlpha }
                .background(Color(0xFF101115).copy(alpha = 0.68f), CircleShape)
                .border(0.5.dp, Color.White.copy(alpha = 0.14f), CircleShape)
                .padding(horizontal = 6.dp, vertical = 2.dp),
        ) {
            Text(
                text = pillText,
                color = Color.White.copy(alpha = 0.88f),
                fontSize = 9.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}

/**
 * Indeterminate, not "N of M" like Library's [PageProcessingBanner] — a page's docId can carry
 * items from more than one save-batch over this process's lifetime (PageProcessingTracker never
 * trims), so a "total" scoped to just this document would be misleading. [pendingCount] alone
 * ("N pages processing") is honest and still tells the user why new pages keep appearing.
 */
@Composable
private fun DocumentPageProcessingBanner(pendingCount: Int) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(
            if (pendingCount == 1) "Processing 1 page…" else "Processing $pendingCount pages…",
            style = MaterialTheme.typography.bodySmall,
            color = canvasForeground(MaterialTheme.colorScheme.onSurfaceVariant),
        )
        Spacer(Modifier.height(4.dp))
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    }
}
