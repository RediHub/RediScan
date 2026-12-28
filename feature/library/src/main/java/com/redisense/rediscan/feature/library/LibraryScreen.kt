package com.redisense.rediscan.feature.library

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import com.redisense.rediscan.core.data.AppUpdateStatus
import com.redisense.rediscan.core.data.ImageImportBannerSnapshot
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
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
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.redisense.rediscan.core.data.SyncProgress
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import kotlinx.coroutines.delay
import kotlin.math.abs
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.ui.graphics.RectangleShape
import com.redisense.rediscan.core.ui.FrostedFloatingPillBar
import com.redisense.rediscan.core.ui.LiquidGlassBlueFabSurface
import com.redisense.rediscan.core.ui.LocalFloatingBarBottomPadding
import com.redisense.rediscan.core.ui.RsBottomDialog
import com.redisense.rediscan.core.ui.RsCollapsingScaffold
import com.redisense.rediscan.core.ui.RsSelectionCircle
import com.redisense.rediscan.core.ui.RsSineInOut80
import com.redisense.rediscan.core.ui.RsTokens
import com.redisense.rediscan.core.ui.RsTooltipBox
import com.redisense.rediscan.core.ui.RsTooltipIconButton
import com.redisense.rediscan.core.ui.R as CoreUiR
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Draw
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import com.redisense.rediscan.core.ui.FrostedDropdownMenu
import com.redisense.rediscan.core.ui.FrostedMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    onNavigateToFolder: (String) -> Unit,
    onNavigateToDocument: (String) -> Unit,
    onNavigateToCapture: (folderId: String?) -> Unit,
    onExportRequested: (documentIds: List<String>) -> Unit,
    onNavigateToImport: (uris: List<String>, folderId: String?) -> Unit,
    onNavigateToSignatures: () -> Unit,
    onSelectionModeChanged: (Boolean) -> Unit,
    onSearchModeChanged: (Boolean) -> Unit,
    searchContent: @Composable (query: String, onClose: () -> Unit) -> Unit,
    modifier: Modifier = Modifier,
    onNavigateToFolderOrRoot: (String?) -> Unit = { id -> if (id != null) onNavigateToFolder(id) },
    onReviewPreparedImages: (ImageImportBannerSnapshot.Ready) -> Unit = {},
    viewModel: LibraryViewModel = hiltViewModel(),
    syncViewModel: SyncViewModel = hiltViewModel(),
) {
    LibraryChrome {
    val haptic = LocalHapticFeedback.current
    val content by viewModel.content.collectAsStateWithLifecycle()
    val rows = content.rows
    val viewport = rememberLibraryViewport(content.sort, content.direction)
    var searchActive by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    val closeSearch = { searchActive = false; searchQuery = "" }
    LaunchedEffect(searchActive) { onSearchModeChanged(searchActive) }
    DisposableEffect(Unit) { onDispose { onSearchModeChanged(false) } }
    val breadcrumb by viewModel.breadcrumb.collectAsStateWithLifecycle()
    val sort by viewModel.sort.collectAsStateWithLifecycle()
    val selectedIds by viewModel.selectedIds.collectAsStateWithLifecycle()
    val selectionMode by viewModel.selectionMode.collectAsStateWithLifecycle()
    val newDocumentIds by viewModel.newDocumentIds.collectAsStateWithLifecycle()
    val newFolderIds by viewModel.newFolderIds.collectAsStateWithLifecycle()
    val pendingRevealDocumentId by viewModel.pendingRevealDocumentId.collectAsStateWithLifecycle()
    val sortDirection by viewModel.sortDirection.collectAsStateWithLifecycle()
    LaunchedEffect(selectionMode) { onSelectionModeChanged(selectionMode) }
    BackHandler(enabled = selectionMode) { viewModel.clearSelection() }
    BackHandler(enabled = searchActive, onBack = closeSearch)
    val importBannerState by viewModel.importBannerState.collectAsStateWithLifecycle()
    val imageImportBannerState by viewModel.imageImportBannerState.collectAsStateWithLifecycle()
    val appUpdateState by viewModel.appUpdateState.collectAsStateWithLifecycle()
    var dismissedUpdateVersion by rememberSaveable { mutableStateOf<String?>(null) }
    val pageBatchProgress by viewModel.pageBatchProgress.collectAsStateWithLifecycle()
    val viewMode by viewModel.viewMode.collectAsStateWithLifecycle()
    val driveStatus by syncViewModel.status.collectAsStateWithLifecycle()
    val connected by syncViewModel.connected.collectAsStateWithLifecycle()
    val lastSyncedAt by syncViewModel.lastSyncedAt.collectAsStateWithLifecycle()
    val activeProviderId by syncViewModel.activeProviderId.collectAsStateWithLifecycle()
    val importPrompt by viewModel.importPrompt.collectAsStateWithLifecycle()
    val isOnline by syncViewModel.isOnline.collectAsStateWithLifecycle()
    val pendingCount by syncViewModel.pendingCount.collectAsStateWithLifecycle()
    val pendingEntityIds by syncViewModel.pendingEntityIds.collectAsStateWithLifecycle()
    val pendingUploadDocIds by syncViewModel.pendingUploadDocIds.collectAsStateWithLifecycle()
    val pausedReason by syncViewModel.pausedReason.collectAsStateWithLifecycle()
    val syncProgress by syncViewModel.syncProgress.collectAsStateWithLifecycle()
    val docProgress by syncViewModel.docProgress.collectAsStateWithLifecycle()
    val isSyncingNow = (driveStatus is SyncStatus.Syncing) || (syncProgress != null)
    val decoratedRows = remember(rows, pendingEntityIds, pendingUploadDocIds, docProgress, isOnline, isSyncingNow) {
        rows.map { row ->
            val fraction = docProgress[row.id]
            val hasPendingChanges = row.id in pendingEntityIds || row.id in pendingUploadDocIds
            row.copy(
                isSyncing = fraction != null || (hasPendingChanges && isSyncingNow),
                syncFraction = fraction,
                isOffline = hasPendingChanges && !isOnline,
                isNotDownloaded = !row.isFolder && row.pageCount > 0 && row.thumbnailUri == null,
            )
        }
    }
    var highlightedDocId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(highlightedDocId) {
        val id = highlightedDocId ?: return@LaunchedEffect
        kotlinx.coroutines.delay(950L)
        if (highlightedDocId == id) highlightedDocId = null
    }
    LaunchedEffect(pendingRevealDocumentId, decoratedRows, viewMode, selectionMode, searchQuery) {
        val docId = pendingRevealDocumentId ?: return@LaunchedEffect
        if (selectionMode || searchQuery.isNotBlank()) return@LaunchedEffect
        val targetIndex = decoratedRows.indexOfFirst { it.id == docId }
        if (targetIndex < 0) return@LaunchedEffect
        if (viewMode == LibraryViewMode.GRID) {
            viewport.grid.animateScrollToItem(targetIndex)
        } else {
            viewport.list.animateScrollToItem(targetIndex)
        }
        highlightedDocId = docId
        viewModel.consumeRevealDocument(docId)
    }
    val showBatteryCard by syncViewModel.showBatteryCard.collectAsStateWithLifecycle()
    val selectedDetails by viewModel.selectedDetails.collectAsStateWithLifecycle()

    var showNewFolderDialog by remember { mutableStateOf(false) }
    var showFolderPicker by remember { mutableStateOf(false) }
    var showCopyFolderPicker by remember { mutableStateOf(false) }
    var completionBanner by remember { mutableStateOf<Pair<String, String?>?>(null) }
    var showNextcloudConnectDialog by remember { mutableStateOf(false) }
    var showImportTypeSheet by remember { mutableStateOf(false) }
    var pendingCertTrust by remember { mutableStateOf<com.redisense.rediscan.sync.webdav.CertTrustRequest?>(null) }

    val consentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result -> syncViewModel.onConsentResult(result.data) }
    val eventLifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(syncViewModel, eventLifecycle) {
        eventLifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            syncViewModel.pendingConsent.collect { intentSender ->
                try {
                    consentLauncher.launch(IntentSenderRequest.Builder(intentSender).build())
                } catch (_: Exception) {
                    syncViewModel.onConsentResult(null)
                }
            }
        }
    }
    LaunchedEffect(syncViewModel, eventLifecycle) {
        eventLifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            syncViewModel.pendingCertTrust.collect { request -> pendingCertTrust = request }
        }
    }

    val imagePickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(),
    ) { uris -> if (uris.isNotEmpty()) onNavigateToImport(uris.map { it.toString() }, viewModel.folderId) }
    val pdfPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris -> if (uris.isNotEmpty()) onNavigateToImport(uris.map { it.toString() }, viewModel.folderId) }

    importPrompt?.let { prompt ->
        RsBottomDialog(
            title = "Existing scans found",
            onDismissRequest = viewModel::dismissImport,
            confirmLabel = "Import",
            onConfirm = viewModel::confirmImport,
        ) {
            Text(
                "Import them? (${prompt.pageCount} pages, ${prompt.documentCount} documents)",
                color = LibraryMutedText,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }

    if (showImportTypeSheet) {
        RsBottomDialog(
            title = "Import",
            onDismissRequest = { showImportTypeSheet = false },
            confirmLabel = "Cancel",
            onConfirm = { showImportTypeSheet = false },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF323236))
                        .clickable {
                            showImportTypeSheet = false
                            imagePickerLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                            )
                        }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Icon(
                        painter = painterResource(CoreUiR.drawable.ic_rs_import),
                        contentDescription = null,
                        tint = RsTokens.PrimaryBlueHigh,
                        modifier = Modifier.size(22.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "Images",
                            style = MaterialTheme.typography.titleSmall,
                            color = RsTokens.TextPrimary,
                        )
                        Text(
                            "Select photos from gallery",
                            style = MaterialTheme.typography.bodySmall,
                            color = RsTokens.TextSecondary,
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF323236))
                        .clickable {
                            showImportTypeSheet = false
                            pdfPickerLauncher.launch(arrayOf("application/pdf"))
                        }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Icon(
                        painter = painterResource(CoreUiR.drawable.ic_rs_pdf),
                        contentDescription = null,
                        tint = RsTokens.PrimaryBlueHigh,
                        modifier = Modifier.size(22.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "PDF document",
                            style = MaterialTheme.typography.titleSmall,
                            color = RsTokens.TextPrimary,
                        )
                        Text(
                            "Select PDF files",
                            style = MaterialTheme.typography.bodySmall,
                            color = RsTokens.TextSecondary,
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
    if (showNewFolderDialog) {
        TextInputDialog(
            title = "New folder",
            initialValue = "",
            confirmLabel = "Create",
            onConfirm = { name -> viewModel.createFolder(name); showNewFolderDialog = false },
            onDismiss = { showNewFolderDialog = false },
        )
    }

    if (showFolderPicker) {
        FolderPickerDialog(
            excludeFolderIds = viewModel.selectedFolderIds(),
            selectedCount = selectedIds.size,
            previewThumbnailUri = decoratedRows.firstOrNull { it.id in selectedIds }?.let { it.thumbnailUris.firstOrNull() ?: it.thumbnailUri },
            currentSourceFolderId = viewModel.folderId,
            isCopy = false,
            onPicked = { destFolderId ->
                viewModel.moveSelected(destFolderId)
                showFolderPicker = false
                completionBanner = "Move completed." to destFolderId
            },
            onDismiss = { showFolderPicker = false },
        )
    }

    if (showCopyFolderPicker) {
        FolderPickerDialog(
            excludeFolderIds = emptySet(), // copying a folder into its own descendant just fails the cycle check server-side; copying it into itself isn't a self-reference the way move's "into itself" is
            confirmLabel = "Copy here",
            selectedCount = selectedIds.size,
            previewThumbnailUri = decoratedRows.firstOrNull { it.id in selectedIds }?.let { it.thumbnailUris.firstOrNull() ?: it.thumbnailUri },
            currentSourceFolderId = viewModel.folderId,
            isCopy = true,
            onPicked = { destFolderId ->
                viewModel.copySelected(destFolderId)
                showCopyFolderPicker = false
                completionBanner = "Copy completed." to destFolderId
            },
            onDismiss = { showCopyFolderPicker = false },
        )
    }

    if (showNextcloudConnectDialog) {
        NextcloudConnectDialog(
            onConnect = { serverUrl, username, appPassword ->
                showNextcloudConnectDialog = false
                syncViewModel.onConnectNextcloudClicked(serverUrl, username, appPassword)
            },
            onDismiss = { showNextcloudConnectDialog = false },
        )
    }

    pendingCertTrust?.let { request ->
        RsBottomDialog(
            title = "Untrusted certificate",
            onDismissRequest = { syncViewModel.onCertTrustDecision(false); pendingCertTrust = null },
            confirmLabel = "Trust",
            onConfirm = { syncViewModel.onCertTrustDecision(true); pendingCertTrust = null },
        ) {
            Text(
                "The certificate for ${request.host} isn't signed by a known authority.\n\nFingerprint (SHA-256):\n${request.fingerprint}",
                color = LibraryMutedText,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }

    var showRenameDialog by remember { mutableStateOf(false) }
    if (showRenameDialog) {
        TextInputDialog(
            title = "Rename folder",
            initialValue = breadcrumb.lastOrNull()?.name.orEmpty(),
            confirmLabel = "Rename",
            onConfirm = { newName -> viewModel.renameCurrentFolder(newName); showRenameDialog = false },
            onDismiss = { showRenameDialog = false },
        )
    }
    val floatingNavBottom = LocalFloatingBarBottomPadding.current
    val libraryBackdropLayer = rememberGraphicsLayer()
    var libraryLayerOrigin by remember { mutableStateOf(Offset.Zero) }
    var selectionBarOrigin by remember { mutableStateOf(Offset.Zero) }
    var fabScrollPx by remember { mutableFloatStateOf(0f) }
    val fabScrollEnergy = remember { Animatable(0f) }
    var fabScrollTick by remember { mutableIntStateOf(0) }
    var fabLastDeltaPx by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(fabScrollTick) {
        if (fabScrollTick > 0) {
            fabScrollEnergy.snapTo((fabScrollEnergy.value + fabLastDeltaPx / 36f).coerceIn(0.30f, 1f))
            delay(75)
            fabScrollEnergy.animateTo(0f, tween(420))
        }
    }
    val onFabScrollDelta: (Float) -> Unit = { dy ->
        if (abs(dy) > 0.5f) {
            fabScrollPx += dy
            fabLastDeltaPx = abs(dy)
            fabScrollTick++
        }
    }
    val fabScrollConnection = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                onFabScrollDelta(consumed.y)
                return Offset.Zero
            }
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
    RsCollapsingScaffold(
        title = if (selectionMode) "${selectedIds.size} selected" else breadcrumb.lastOrNull()?.name ?: "Library",
        expanded = !searchActive,
        onHeaderScroll = onFabScrollDelta,
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(fabScrollConnection)
            .then(if (searchActive) Modifier.imePadding() else Modifier)
            .onGloballyPositioned { libraryLayerOrigin = it.positionInRoot() }
            .drawWithContent {
                if (selectionMode || !searchActive) {
                    libraryBackdropLayer.record { this@drawWithContent.drawContent() }
                    drawLayer(libraryBackdropLayer)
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
                TextButton(onClick = viewModel::clearSelection) {
                    Text("Cancel", color = RsTokens.PrimaryBlueHigh, fontWeight = FontWeight.SemiBold)
                }
            } else if (!searchActive) {
                if (viewModel.folderId != null) {
                    RsTooltipIconButton(
                        tooltip = "Rename folder",
                        onClick = { showRenameDialog = true },
                    ) {
                        Icon(
                            painter = painterResource(CoreUiR.drawable.ic_rs_rename),
                            contentDescription = null,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                RsTooltipIconButton(
                    tooltip = "Create folder",
                    onClick = { showNewFolderDialog = true },
                ) {
                    Icon(painter = painterResource(CoreUiR.drawable.ic_rs_create_folder), contentDescription = null)
                }
                RsTooltipIconButton(
                    tooltip = "Import",
                    onClick = { showImportTypeSheet = true },
                ) {
                    Icon(painter = painterResource(CoreUiR.drawable.ic_rs_import), contentDescription = null)
                }
                RsTooltipIconButton(
                    tooltip = "Signatures",
                    onClick = onNavigateToSignatures,
                ) {
                    Icon(painter = painterResource(CoreUiR.drawable.ic_rs_signature), contentDescription = null)
                }
                RsTooltipIconButton(
                    tooltip = if (viewMode == LibraryViewMode.LIST) "Grid view" else "List view",
                    onClick = { viewModel.setViewMode(if (viewMode == LibraryViewMode.LIST) LibraryViewMode.GRID else LibraryViewMode.LIST) },
                ) {
                    Icon(
                        painter = painterResource(if (viewMode == LibraryViewMode.LIST) CoreUiR.drawable.ic_rs_grid else CoreUiR.drawable.ic_rs_list),
                        contentDescription = null,
                    )
                }
            }
        },
        subHeader = {
            if (viewModel.folderId != null && breadcrumb.isNotEmpty() && !searchActive) {
                RsBreadcrumbBar(
                    segments = breadcrumb.map { it.name },
                    onSelectSegment = { idx ->
                        val targetId = if (idx < 0) null else breadcrumb[idx].id
                        if (targetId != viewModel.folderId) onNavigateToFolderOrRoot(targetId)
                    },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            LibrarySearchInput(
                active = searchActive,
                query = searchQuery,
                onQueryChange = { searchQuery = it },
                onActivate = { searchActive = true },
                onClose = closeSearch,
                enabled = !selectionMode,
            )
        },
    ) {
        val context = LocalContext.current
        Column(modifier = Modifier.fillMaxSize()) {
            if (searchActive) {
                searchContent(searchQuery, closeSearch)
            } else {
            SyncStatusLine(
                pausedReason = pausedReason,
                activeProviderId = activeProviderId,
                isConnected = connected,
                isSyncing = isSyncingNow,
                syncProgress = syncProgress,
                syncError = (driveStatus as? SyncStatus.Error)?.message,
                isOnline = isOnline,
                pendingCount = pendingCount,
                lastSyncedAt = lastSyncedAt,
                onSyncNowClicked = syncViewModel::onSyncNowClicked,
                trailingContent = {
                    if (!selectionMode) LibrarySortControl(sort, sortDirection, viewModel::setSort, viewModel::setSortDirection)
                },
                onFixNowClicked = {
                    when (pausedReason) {
                        "AUTH_DEAD" -> when (activeProviderId) {
                            com.redisense.rediscan.sync.gdrive.GDRIVE_PROVIDER_ID -> syncViewModel.onConnectDriveClicked()
                            com.redisense.rediscan.sync.webdav.NEXTCLOUD_PROVIDER_ID -> showNextcloudConnectDialog = true
                        }
                        "QUOTA_FULL" -> {
                            val url = when (activeProviderId) {
                                com.redisense.rediscan.sync.gdrive.GDRIVE_PROVIDER_ID -> "https://one.google.com/storage"
                                com.redisense.rediscan.sync.webdav.NEXTCLOUD_PROVIDER_ID -> null
                                else -> null
                            }
                            url?.let {
                                context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(it)))
                            }
                        }
                    }
                },
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .height(2.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (connected && isSyncingNow) {
                    val p = syncProgress
                    if (p != null && p.total > 0) {
                        LinearProgressIndicator(
                            progress = { (p.done.toFloat() / p.total.toFloat()).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxSize())
                    }
                } else {
                    androidx.compose.material3.HorizontalDivider(color = LibraryOutline)
                }
            }
            val updateStatus = appUpdateState.status
            val bannerVersion = when (updateStatus) {
                is AppUpdateStatus.Downloading -> updateStatus.versionName
                is AppUpdateStatus.ReadyToInstall -> updateStatus.versionName
                is AppUpdateStatus.Installing -> updateStatus.versionName
                else -> null
            }
            if (bannerVersion != null && dismissedUpdateVersion != bannerVersion) {
                val downloading = updateStatus as? AppUpdateStatus.Downloading
                val installing = updateStatus as? AppUpdateStatus.Installing
                AppUpdateBanner(
                    versionName = bannerVersion,
                    isDownloading = downloading != null,
                    isInstalling = installing != null,
                    progress = downloading?.progress ?: installing?.progress,
                    onInstall = viewModel::installStagedUpdate,
                    onDismiss = { dismissedUpdateVersion = bannerVersion },
                )
            }
            imageImportBannerState?.let {
                ImageImportProgressBanner(
                    state = it,
                    onReview = {
                        if (it is ImageImportBannerSnapshot.Ready) onReviewPreparedImages(it)
                    },
                    onCancelOrDiscard = viewModel::cancelOrDiscardImageImport,
                )
            }
            importBannerState?.let {
                ImportProgressBanner(
                    state = it,
                    onPause = viewModel::pauseImport,
                    onResume = viewModel::resumeImport,
                    onCancel = viewModel::cancelImport,
                )
            }
            pageBatchProgress?.let { PageProcessingBanner(current = it.current, total = it.total) }
            if (showBatteryCard) {
                OemBatteryCard(onDismiss = syncViewModel::dismissBatteryCard)
            }
            Box(modifier = Modifier.fillMaxSize().weight(1f)) {
            if (rows.isEmpty()) {
                EmptyLibraryState(modifier = Modifier.fillMaxSize())
            } else if (viewMode == LibraryViewMode.GRID) {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 148.dp),
                    state = viewport.grid,
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, end = 16.dp, bottom = 104.dp + floatingNavBottom, top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .dragSelectAfterLongPress(
                            gridState = viewport.grid,
                            orderedIds = decoratedRows.map { it.id },
                            currentSelection = { selectedIds },
                            onSelectionChange = viewModel::setSelectedIds,
                        ),
                ) {
                    gridItems(
                        decoratedRows,
                        key = { it.id },
                        contentType = { if (it.isFolder) "folder" else "document" },
                    ) { row ->
                        LibraryGridItem(
                            thumbnailUri = row.thumbnailUri,
                            name = row.name,
                            identityLine = row.identityLine,
                            isFolder = row.isFolder,
                            isNew = if (row.isFolder) row.id in newFolderIds else row.id in newDocumentIds,
                            isHighlighted = row.id == highlightedDocId,
                            selected = row.id in selectedIds,
                            selectionMode = selectionMode,
                            onClick = {
                                if (selectionMode) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                viewModel.onRowClicked(row.id, onNavigateToFolder, onNavigateToDocument)
                            },
                            onLongClick = null,
                            isRecovered = row.isRecovered,
                            hasConflict = row.hasConflict,
                            isSyncing = row.isSyncing,
                            syncFraction = row.syncFraction,
                            isOffline = row.isOffline,
                            isNotDownloaded = row.isNotDownloaded,
                            thumbnailUris = row.thumbnailUris,
                            trailingContent = if (!selectionMode) {
                                {
                                    RowMoreMenu(
                                        currentName = row.name,
                                        onRename = { newName -> viewModel.rename(row.id, newName) },
                                        onDetails = if (!row.isFolder) { { viewModel.loadDocumentDetails(row.id) } } else null,
                                        onDelete = { viewModel.deleteItem(row.id) },
                                    )
                                }
                            } else null,
                        )
                    }
                }
            } else {
                LazyColumn(
                    state = viewport.list,
                    modifier = Modifier
                        .fillMaxSize()
                        .dragSelectAfterLongPress(
                            listState = viewport.list,
                            orderedIds = decoratedRows.map { it.id },
                            currentSelection = { selectedIds },
                            onSelectionChange = viewModel::setSelectedIds,
                        ),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 104.dp + floatingNavBottom),
                ) {
                    itemsIndexed(
                        decoratedRows,
                        key = { _, it -> it.id },
                        contentType = { _, it -> if (it.isFolder) "folder" else "document" },
                    ) { index, row ->
                        val shape = when {
                            decoratedRows.size == 1 -> RoundedCornerShape(RsTokens.CardCornerRadius)
                            index == 0 -> RoundedCornerShape(topStart = RsTokens.CardCornerRadius, topEnd = RsTokens.CardCornerRadius)
                            index == decoratedRows.lastIndex -> RoundedCornerShape(bottomStart = RsTokens.CardCornerRadius, bottomEnd = RsTokens.CardCornerRadius)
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
                                isFolder = row.isFolder,
                                isNew = if (row.isFolder) row.id in newFolderIds else row.id in newDocumentIds,
                                isHighlighted = row.id == highlightedDocId,
                                selected = row.id in selectedIds,
                                selectionMode = selectionMode,
                                onClick = {
                                    if (selectionMode) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    viewModel.onRowClicked(row.id, onNavigateToFolder, onNavigateToDocument)
                                },
                                onLongClick = null,
                                hasConflict = row.hasConflict,
                                isRecovered = row.isRecovered,
                                isSyncing = row.isSyncing,
                                syncFraction = row.syncFraction,
                                isOffline = row.isOffline,
                                isNotDownloaded = row.isNotDownloaded,
                                showDivider = index < decoratedRows.lastIndex,
                                thumbnailUris = row.thumbnailUris,
                                trailingContent = {
                                    RowMoreMenu(
                                        currentName = row.name,
                                        onRename = { newName -> viewModel.rename(row.id, newName) },
                                        onDetails = if (!row.isFolder) { { viewModel.loadDocumentDetails(row.id) } } else null,
                                        onDelete = { viewModel.deleteItem(row.id) },
                                    )
                                },
                            )
                        }
                    }
                }
            }
            }
            }
        }
    }
    // BottomNavBar pill sits 10.dp above navBarInset and is 64.dp tall (top = navBarInset + 74.dp),
    // so 74.dp here leaves an exact 16.dp gap above the floating nav bar on both 3-button & gesture nav.
    val fabNavBarClearance = if (floatingNavBottom > 0.dp) 74.dp else 0.dp
    completionBanner?.let { (msg, destId) ->
        RsCompletionPill(
            message = msg,
            actionLabel = "Show in folder",
            onAction = { onNavigateToFolderOrRoot(destId) },
            onDismiss = { completionBanner = null },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 16.dp + fabNavBarClearance + 76.dp),
        )
    }

    var scanFabOrigin by remember { mutableStateOf(Offset.Zero) }
    val scanFabInteractionSource = remember { MutableInteractionSource() }
    val scanFabPressed by scanFabInteractionSource.collectIsPressedAsState()
    val scanFabScale by animateFloatAsState(
        targetValue = if (scanFabPressed) 0.94f else 1f,
        animationSpec = spring(dampingRatio = 0.75f, stiffness = 500f),
        label = "scanFabPressScale",
    )
    AnimatedVisibility(
        visible = !selectionMode && !searchActive,
        enter = scaleIn(spring(dampingRatio = 0.75f, stiffness = 420f)) + fadeIn(tween(180)),
        exit = scaleOut(tween(140)) + fadeOut(tween(120)),
        modifier = Modifier
            .align(Alignment.BottomEnd)
            .navigationBarsPadding()
            .padding(end = 16.dp, bottom = 16.dp + fabNavBarClearance),
    ) {
        RsTooltipBox(tooltip = "Scan") { onLongClick ->
            val isGridView = viewMode == LibraryViewMode.GRID
            LiquidGlassBlueFabSurface(
                backdropLayer = libraryBackdropLayer,
                offsetFromLayer = scanFabOrigin - libraryLayerOrigin,
                shape = RoundedCornerShape(18.dp),
                cornerRadius = 18.dp,
                scrollOffsetPx = if (isGridView) 0f else -fabScrollPx,
                scrollEnergy = if (isGridView) 0f else fabScrollEnergy.value,
                modifier = Modifier
                    .size(60.dp)
                    .graphicsLayer {
                        scaleX = scanFabScale
                        scaleY = scanFabScale
                    }
                    .onGloballyPositioned { scanFabOrigin = it.positionInRoot() }
                    .semantics { contentDescription = "Scan document" }
                    .combinedClickable(
                        interactionSource = scanFabInteractionSource,
                        indication = null,
                        onClick = { onNavigateToCapture(viewModel.folderId) },
                        onLongClick = onLongClick,
                    ),
            ) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(CoreUiR.drawable.ic_rs_scan),
                        contentDescription = null,
                        tint = RsTokens.TextPrimary,
                        modifier = Modifier.size(26.dp),
                    )
                }
            }
        }
    }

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
            backdropLayer = libraryBackdropLayer,
            offsetFromLayer = selectionBarOrigin - libraryLayerOrigin,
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
                BottomBarAction(
                    painter = painterResource(CoreUiR.drawable.ic_rs_pdf),
                    label = "Export",
                    tint = Color(0xFFF3F3F6),
                    onClick = {
                        val ids = viewModel.exportableDocumentIds()
                        if (ids.isNotEmpty()) onExportRequested(ids) // folder-only selection has nothing to export
                    },
                )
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
    }
}

internal val RsDeleteRed = Color(0xFFFF5E5E)

@Composable
internal fun BottomBarAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .alpha(if (enabled) 1f else 0.4f)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp),
    ) {
        // Icon()'s tint param, when Color.Unspecified, skips LocalContentColor entirely and
        // renders the vector's own baked-in fill (black, for these Material icons) — the actual
        // cause of "black icons on a dark theme," not a missing-tint oversight. Resolving the
        // default here (not Color.Unspecified) fixes every BottomBarAction call site at once.
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(26.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = tint)
    }
}

@Composable
internal fun BottomBarAction(
    painter: Painter,
    label: String,
    onClick: () -> Unit,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .alpha(if (enabled) 1f else 0.4f)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp),
    ) {
        Icon(painter, contentDescription = label, tint = tint, modifier = Modifier.size(24.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = tint)
    }
}

/**
 * Always-visible line below the title row — today's only status text was buried in the
 * overflow menu (SPEC gap). Priority ladder, first match wins: persistent paused banner >
 * syncing > offline-with-pending > last-synced > never-synced.
 */
/** Mirrors app module's RediScanColors.DarkAmber/LightAmber — duplicated, not shared, same rationale as LibraryRowItem/DocumentDetailScreen's copies. */
private val DarkAmberColor = Color(0xFFEBA941)
private val LightAmberColor = Color(0xFFA36000)

@Composable
private fun syncPausedAmberColor(): Color = if (isSystemInDarkTheme()) DarkAmberColor else LightAmberColor

@Composable
internal fun SyncStatusLine(
    pausedReason: String?,
    activeProviderId: String?,
    isSyncing: Boolean,
    syncProgress: SyncProgress?,
    isOnline: Boolean,
    pendingCount: Int,
    lastSyncedAt: Long?,
    onFixNowClicked: () -> Unit,
    isConnected: Boolean = activeProviderId != null,
    syncError: String? = null,
    onSyncNowClicked: () -> Unit = {},
    trailingContent: @Composable () -> Unit = {},
) {
    if (pausedReason != null) {
        val amber = syncPausedAmberColor()
        val message = when (pausedReason) {
            "AUTH_DEAD" -> "Sync paused · Sign-in expired"
            "QUOTA_FULL" -> "Sync paused · ${providerDisplayName(activeProviderId)} is full"
            else -> "Sync paused"
        }
        // Persistent banner, not a dismissible toast — deliberately never auto-hides (design's own note: "calm, but permanently present until resolved").
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(amber.copy(alpha = 0.16f))
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = painterResource(CoreUiR.drawable.ic_rs_cloud_sync_error),
                contentDescription = "Sync paused",
                tint = amber,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(12.dp))
            Text(
                message,
                color = amber,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                "Fix now",
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(amber.copy(alpha = 0.35f))
                    .clickable(onClick = onFixNowClicked)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )

        }
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.End) {
            trailingContent()
        }
        return
    }

    val cloudIconRes: Int
    val cloudTint: Color
    val cloudDesc: String
    val canManualSync: Boolean
    val statusText: String
    val statusColor: Color
    when {
        !isConnected -> {
            cloudIconRes = CoreUiR.drawable.ic_rs_cloud_sync_off
            cloudTint = MaterialTheme.colorScheme.onSurfaceVariant
            cloudDesc = "Sync off"
            canManualSync = false
            statusText = "Sync off"
            statusColor = MaterialTheme.colorScheme.onSurfaceVariant
        }
        isSyncing -> {
            cloudIconRes = CoreUiR.drawable.ic_rs_cloud_syncing
            cloudTint = MaterialTheme.colorScheme.primary
            cloudDesc = "Syncing"
            canManualSync = false
            statusText = syncProgress?.let { p ->
                if (p.total > 0) "${p.phase} ${p.done} of ${p.total}…" else "${p.phase}…"
            } ?: "Syncing…"
            statusColor = MaterialTheme.colorScheme.primary
        }
        syncError != null -> {
            cloudIconRes = CoreUiR.drawable.ic_rs_cloud_sync_error
            cloudTint = MaterialTheme.colorScheme.error
            cloudDesc = "Sync failed"
            canManualSync = true
            statusText = "Sync failed"
            statusColor = MaterialTheme.colorScheme.error
        }
        lastSyncedAt == null -> {
            cloudIconRes = CoreUiR.drawable.ic_rs_cloud_welcome
            cloudTint = MaterialTheme.colorScheme.onSurfaceVariant
            cloudDesc = "Not synced yet"
            canManualSync = true
            statusText = "Not synced yet"
            statusColor = MaterialTheme.colorScheme.onSurfaceVariant
        }
        else -> {
            cloudIconRes = CoreUiR.drawable.ic_rs_cloud_sync_on
            cloudTint = MaterialTheme.colorScheme.onSurfaceVariant
            cloudDesc = "Sync now"
            canManualSync = true
            statusText = if (!isOnline && pendingCount > 0) {
                "Offline · $pendingCount changes pending"
            } else {
                "Synced ${formatRelativeTime(lastSyncedAt)}"
            }
            statusColor = MaterialTheme.colorScheme.onSurfaceVariant
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth().height(34.dp).padding(start = 10.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(8.dp))
                .then(if (canManualSync) Modifier.clickable(onClick = onSyncNowClicked) else Modifier),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.size(32.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (isSyncing) {
                    SyncingCloudIcon(
                        tint = cloudTint,
                        contentDescription = cloudDesc,
                        modifier = Modifier.size(20.dp),
                    )
                } else {
                    Icon(
                        painter = painterResource(cloudIconRes),
                        contentDescription = cloudDesc,
                        tint = cloudTint,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Spacer(Modifier.width(6.dp))
            Text(
                statusText,
                style = MaterialTheme.typography.bodySmall,
                color = statusColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }

        trailingContent()
    }
}

/** Captured pages drain through PageProcessingQueue one at a time — this just says so, no pause/cancel control (unlike import, there's nothing safe to interrupt mid-warp). */
@Composable
private fun PageProcessingBanner(current: Int, total: Int) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(
            "Processing $current of $total pages…",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(4.dp))
        LinearProgressIndicator(
            progress = { if (total > 0) current / total.toFloat() else 0f },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun ImportProgressBanner(state: ImportBannerState, onPause: () -> Unit, onResume: () -> Unit, onCancel: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(RsTokens.CardSurface)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                when {
                    state.isPaused && state.total > 0 -> "Paused — ${state.current} of ${state.total} pages"
                    state.isPaused -> "Paused"
                    state.total > 0 -> "Importing ${state.current} of ${state.total} pages…"
                    else -> "Importing…"
                },
                style = MaterialTheme.typography.bodySmall,
                color = RsTokens.TextPrimary,
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (state.total > 0) {
                LinearProgressIndicator(
                    progress = { state.current / state.total.toFloat() },
                    modifier = Modifier.weight(1f),
                    color = RsTokens.PrimaryBlue,
                )
            } else {
                LinearProgressIndicator(
                    modifier = Modifier.weight(1f),
                    color = RsTokens.PrimaryBlue,
                )
            }
            if (state.isPaused) {
                IconButton(onClick = onResume, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Filled.PlayArrow,
                        contentDescription = "Resume import",
                        tint = RsTokens.PrimaryBlueHigh,
                        modifier = Modifier.size(18.dp),
                    )
                }
            } else {
                IconButton(onClick = onPause, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Filled.Pause,
                        contentDescription = "Pause import",
                        tint = RsTokens.TextPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            IconButton(onClick = onCancel, modifier = Modifier.size(32.dp)) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = "Cancel import",
                    tint = RsTokens.ErrorRed,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun AppUpdateBanner(
    versionName: String,
    isDownloading: Boolean,
    isInstalling: Boolean,
    progress: Float?,
    onInstall: () -> Unit,
    onDismiss: () -> Unit,
) {
    val isBusy = isDownloading || isInstalling
    val determinate = isBusy && progress != null
    val animatedProgress by animateFloatAsState(
        targetValue = (progress ?: 0f).coerceIn(0f, 1f),
        animationSpec = tween(220),
        label = "updateInstallRingProgress",
    )
    val indeterminatePhase = if (isBusy && progress == null) {
        val transition = rememberInfiniteTransition(label = "updateInstallRingIndeterminate")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1200, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "updateInstallRingPhase",
        ).value
    } else {
        0f
    }
    val trackPath = remember { Path() }
    val segmentPath = remember { Path() }
    val pathMeasure = remember { PathMeasure() }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(RsTokens.CardSurface)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = when {
                isInstalling -> "Installing $versionName…"
                isDownloading -> "Downloading $versionName"
                else -> "Update $versionName ready"
            },
            style = MaterialTheme.typography.bodySmall,
            color = RsTokens.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Box(
            modifier = Modifier
                .height(30.dp)
                .clip(CircleShape)
                .background(RsTokens.PrimaryBlue.copy(alpha = if (isBusy) 0.35f else 1f))
                .drawWithContent {
                    drawContent()
                    if (isBusy) {
                        val strokePx = 1.75.dp.toPx()
                        val inset = strokePx / 2f
                        val w = size.width
                        val h = size.height
                        val r = ((h - strokePx) / 2f).coerceAtLeast(1f)
                        if (w > r * 2f + strokePx) {
                            trackPath.reset()
                            trackPath.moveTo(w / 2f, inset)
                            trackPath.lineTo(w - r - inset, inset)
                            trackPath.arcTo(
                                rect = Rect(w - 2f * r - inset, inset, w - inset, h - inset),
                                startAngleDegrees = -90f,
                                sweepAngleDegrees = 180f,
                                forceMoveTo = false,
                            )
                            trackPath.lineTo(r + inset, h - inset)
                            trackPath.arcTo(
                                rect = Rect(inset, inset, inset + 2f * r, h - inset),
                                startAngleDegrees = 90f,
                                sweepAngleDegrees = 180f,
                                forceMoveTo = false,
                            )
                            trackPath.close()

                            drawPath(
                                path = trackPath,
                                color = Color.White.copy(alpha = 0.18f),
                                style = Stroke(width = strokePx),
                            )
                            pathMeasure.setPath(trackPath, forceClosed = true)
                            val len = pathMeasure.length
                            segmentPath.reset()
                            if (determinate) {
                                if (animatedProgress > 0f) {
                                    pathMeasure.getSegment(
                                        startDistance = 0f,
                                        stopDistance = len * animatedProgress,
                                        destination = segmentPath,
                                        startWithMoveTo = true,
                                    )
                                }
                            } else {
                                val arcLen = len * 0.25f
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
                                color = Color.White,
                                style = Stroke(width = strokePx, cap = StrokeCap.Round),
                            )
                        }
                    }
                }
                .clickable(enabled = !isBusy, onClick = onInstall)
                .padding(horizontal = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = if (isInstalling) "Installing…" else "Install",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (isBusy) Color.White.copy(alpha = 0.65f) else Color.White,
                maxLines = 1,
            )
        }
        IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
            Icon(
                Icons.Filled.Close,
                contentDescription = "Dismiss update banner",
                tint = RsTokens.TextSecondary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun ImageImportProgressBanner(
    state: ImageImportBannerSnapshot,
    onReview: () -> Unit,
    onCancelOrDiscard: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(RsTokens.CardSurface)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        when (state) {
            is ImageImportBannerSnapshot.Preparing -> {
                Text(
                    if (state.total > 0) {
                        "Preparing ${state.current} of ${state.total} images…"
                    } else {
                        "Preparing images…"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = RsTokens.TextPrimary,
                )
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (state.total > 0) {
                        LinearProgressIndicator(
                            progress = { state.current / state.total.toFloat() },
                            modifier = Modifier.weight(1f),
                            color = RsTokens.PrimaryBlue,
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier.weight(1f),
                            color = RsTokens.PrimaryBlue,
                        )
                    }
                    IconButton(onClick = onCancelOrDiscard, modifier = Modifier.size(32.dp)) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = "Cancel image preparation",
                            tint = RsTokens.ErrorRed,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
            is ImageImportBannerSnapshot.Ready -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        if (state.pageCount == 1) "1 image ready for review" else "${state.pageCount} images ready for review",
                        style = MaterialTheme.typography.bodySmall,
                        color = RsTokens.TextPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    androidx.compose.material3.Button(
                        onClick = onReview,
                        shape = RoundedCornerShape(20.dp),
                        colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                            containerColor = RsTokens.PrimaryBlue,
                            contentColor = Color.White,
                        ),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                        modifier = Modifier.height(30.dp),
                    ) {
                        Text("Review", style = MaterialTheme.typography.labelMedium)
                    }
                    IconButton(onClick = onCancelOrDiscard, modifier = Modifier.size(32.dp)) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = "Discard prepared images",
                            tint = RsTokens.TextSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
            is ImageImportBannerSnapshot.Failed -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "Import failed: ${state.message}",
                        style = MaterialTheme.typography.bodySmall,
                        color = RsTokens.ErrorRed,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onCancelOrDiscard, modifier = Modifier.size(32.dp)) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = "Dismiss import error",
                            tint = RsTokens.TextSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OemBatteryCard(onDismiss: () -> Unit) {
    val context = LocalContext.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(12.dp),
    ) {
        Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            Text(
                "Your phone is blocking background sync",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            Icon(
                Icons.Filled.Close,
                contentDescription = "Dismiss",
                modifier = Modifier.clickable(onClick = onDismiss),
            )
        }
        Row(modifier = Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(
                "Fix it",
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.clickable {
                    context.startActivity(
                        android.content.Intent(
                            android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            android.net.Uri.parse("package:${context.packageName}"),
                        ),
                    )
                    onDismiss()
                },
            )
            Text(
                "Learn more",
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.clickable {
                    context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://dontkillmyapp.com")))
                },
            )
        }
    }
}

/** No strings.xml system exists in this project — a 4-line local `when` isn't worth introducing one for two labels. */
private fun providerDisplayName(providerId: String?): String = when (providerId) {
    com.redisense.rediscan.sync.gdrive.GDRIVE_PROVIDER_ID -> "Google Drive"
    com.redisense.rediscan.sync.webdav.NEXTCLOUD_PROVIDER_ID -> "Nextcloud"
    else -> "provider"
}

// Not private — reused as-is by the app module's Onboarding "connect a provider" step.
@Composable
fun NextcloudConnectDialog(onConnect: (serverUrl: String, username: String, appPassword: String) -> Unit, onDismiss: () -> Unit) {
    var serverUrl by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var appPassword by remember { mutableStateOf("") }

    RsBottomDialog(
        title = "Connect Nextcloud",
        onDismissRequest = onDismiss,
        confirmLabel = "Connect",
        confirmEnabled = serverUrl.isNotBlank() && username.isNotBlank() && appPassword.isNotBlank(),
        onConfirm = { onConnect(serverUrl, username, appPassword) },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = serverUrl,
                onValueChange = { serverUrl = it },
                label = { Text("Server URL") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(value = username, onValueChange = { username = it }, label = { Text("Username") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(
                value = appPassword,
                onValueChange = { appPassword = it },
                label = { Text("App password") },
                singleLine = true,
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Done,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
internal fun BreadcrumbTitle(segments: List<String>, modifier: Modifier = Modifier) {
    val text = if (segments.isEmpty()) "Library" else segments.joinToString(" / ")
    BoxWithConstraints(modifier) {
        val density = LocalDensity.current
        val textMeasurer = rememberTextMeasurer()
        val baseStyle = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold)
        val availableWidth = with(density) { maxWidth.roundToPx() }
        val fontSize = remember(text, availableWidth, density.density, density.fontScale, baseStyle, textMeasurer) {
            (26 downTo 20).firstOrNull { candidate ->
                textMeasurer.measure(
                    text = AnnotatedString(text),
                    style = baseStyle.copy(fontSize = candidate.sp),
                    softWrap = false,
                    maxLines = 1,
                    constraints = Constraints(maxWidth = Constraints.Infinity),
                ).size.width <= availableWidth
            }?.sp ?: 20.sp
        }
        Text(
            text = text,
            modifier = Modifier.fillMaxWidth().basicMarquee(),
            style = baseStyle.copy(fontSize = fontSize),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
        )
    }
}

@Composable
private fun SortMenuItems(
    current: LibrarySort,
    currentDirection: LibrarySortDirection,
    onSortSelected: (LibrarySort) -> Unit,
    onDirectionSelected: (LibrarySortDirection) -> Unit,
) {
    val labels = listOf(
        LibrarySort.NAME to "Name",
        LibrarySort.CREATED to "Created",
        LibrarySort.MODIFIED to "Modified",
        LibrarySort.SIZE to "Size",
        LibrarySort.PAGE_COUNT to "Page count",
    )
    for ((sortMode, label) in labels) {
        val isCurrent = sortMode == current
        DropdownMenuItem(
            text = { Text(label, fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal) },
            onClick = { onSortSelected(sortMode) },
            trailingIcon = if (isCurrent) {{ Icon(Icons.Filled.Check, contentDescription = "Selected") }} else null,
        )
    }
    androidx.compose.material3.HorizontalDivider()
    for ((direction, label) in listOf(
        LibrarySortDirection.ASCENDING to "Ascending",
        LibrarySortDirection.DESCENDING to "Descending",
    )) {
        val isCurrent = direction == currentDirection
        DropdownMenuItem(
            text = { Text(label, fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal) },
            onClick = { onDirectionSelected(direction) },
            trailingIcon = if (isCurrent) {{ Icon(Icons.Filled.Check, contentDescription = "Selected") }} else null,
        )
    }
}

/** Per-row "more" menu (list mode only, non-selection) — Rename + destructive Delete. */
@Composable
internal fun RowMoreMenu(
    currentName: String,
    onRename: (String) -> Unit,
    onDetails: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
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
            items = buildList {
                add(
                    FrostedMenuItem(
                        label = "Rename",
                        onClick = { showRenameDialog = true },
                    ),
                )
                if (onDetails != null) {
                    add(
                        FrostedMenuItem(
                            label = "Details",
                            onClick = onDetails,
                        ),
                    )
                }
                if (onDelete != null) {
                    add(
                        FrostedMenuItem(
                            label = "Delete",
                            isDestructive = true,
                            onClick = onDelete,
                        ),
                    )
                }
            },
        )
    }

    if (showRenameDialog) {
        TextInputDialog(
            title = "Rename",
            initialValue = currentName,
            confirmLabel = "Rename",
            onConfirm = { newName -> onRename(newName); showRenameDialog = false },
            onDismiss = { showRenameDialog = false },
        )
    }
}

@Composable
internal fun TextInputDialog(title: String, initialValue: String, confirmLabel: String, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(initialValue) }
    RsBottomDialog(
        title = title,
        onDismissRequest = onDismiss,
        confirmLabel = confirmLabel,
        confirmEnabled = text.isNotBlank(),
        onConfirm = { if (text.isNotBlank()) onConfirm(text) },
    ) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun EmptyLibraryState(modifier: Modifier = Modifier) {
    // verticalScroll, even though there's nothing to scroll — PullToRefreshBox's pull gesture is
    // nested-scroll-based (same mechanism LazyColumn/LazyVerticalGrid's non-empty branches get
    // for free): a plain Box has no scrollable descendant to dispatch nested scroll at all, so a
    // drag over this content never reached the pull handler, and pull-to-refresh silently did
    // nothing whenever the library (or a folder) was empty.
    Box(modifier = modifier.verticalScroll(rememberScrollState()), contentAlignment = Alignment.Center) {
        Text(
            "No scans yet — tap the scan button to start",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SyncingCloudIcon(
    tint: Color,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    val transition = rememberInfiniteTransition(label = "cloud_sync_upload")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1150, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "cloud_sync_arrow_phase",
    )
    val cloudPath = remember {
        PathParser()
            .parsePathString(
                "M12 18.004h-5.343c-2.572 -0.004 -4.657 -2.011 -4.657 -4.487" +
                    "c0 -2.475 2.085 -4.482 4.657 -4.482" +
                    "c0.393 -1.762 1.794 -3.2 3.675 -3.773" +
                    "c1.88 -0.572 3.956 -0.193 5.444 1" +
                    "c1.488 1.19 2.162 3.007 1.77 4.769h0.99" +
                    "c1.38 0 2.57 0.811 3.128 1.986",
            )
            .toPath()
    }
    val arrowPath = remember {
        PathParser()
            .parsePathString("M19 22v-6M22 19l-3 -3l-3 3")
            .toPath()
    }
    // Smoothly glide arrow upward with gentle fade-in at bottom and fade-out at top.
    val arrowDy = 2.2f - 4.6f * phase
    val arrowAlpha = when {
        phase < 0.25f -> 0.15f + 0.85f * (phase / 0.25f)
        phase > 0.75f -> 0.15f + 0.85f * ((1f - phase) / 0.25f)
        else -> 1f
    }
    Canvas(
        modifier = modifier.semantics {
            this.contentDescription = contentDescription
        },
    ) {
        val sx = size.width / 24f
        val sy = size.height / 24f
        val stroke = Stroke(
            width = 1.55f,
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        )
        withTransform({
            scale(sx, sy, pivot = Offset.Zero)
            translate(left = 0f, top = -1.4f)
        }) {
            drawPath(path = cloudPath, color = tint, style = stroke)
            withTransform({
                translate(left = 0f, top = arrowDy)
            }) {
                drawPath(path = arrowPath, color = tint.copy(alpha = tint.alpha * arrowAlpha), style = stroke)
            }
        }
    }
}
