package com.redisense.rediscan.feature.library

import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.redisense.rediscan.core.ui.FrostedBackdropHost
import com.redisense.rediscan.core.ui.FrostedDropdownMenu
import com.redisense.rediscan.core.ui.FrostedMenuItem
import com.redisense.rediscan.core.ui.RsBottomDialog
import com.redisense.rediscan.core.ui.RsTokens
import com.redisense.rediscan.core.ui.RsTooltipIconButton
import com.redisense.rediscan.core.ui.R as CoreUiR

private val PICKER_SORT_FIELDS = listOf(
    LibrarySort.MODIFIED to "Modified",
    LibrarySort.CREATED to "Created",
    LibrarySort.NAME to "Name",
    LibrarySort.SIZE to "Size",
)

/**
 * Move/Copy destination picker sheet.
 * [excludeFolderIds] filters out folders that can't be a valid target (the folder(s) being moved).
 * [showDocuments]/[onDocumentPicked] additionally list documents in the current folder; tapping a
 * document drills into its pages inside the sheet, and the bottom action button executes the move/copy.
 */
@Composable
fun FolderPickerDialog(
    excludeFolderIds: Set<String>,
    onPicked: (destFolderId: String?) -> Unit,
    onDismiss: () -> Unit,
    viewModel: FolderPickerViewModel = hiltViewModel(),
    showDocuments: Boolean = false,
    excludeDocumentIds: Set<String> = emptySet(),
    onDocumentPicked: ((destDocId: String) -> Unit)? = null,
    confirmLabel: String = "Move here",
    title: String = if (showDocuments) "Select document" else "Select folder",
    selectedCount: Int = 1,
    previewThumbnailUri: Uri? = null,
    currentSourceFolderId: String? = null,
    currentSourceDocumentId: String? = null,
    isCopy: Boolean = confirmLabel.contains("Copy", ignoreCase = true),
) {
    val folderItems by viewModel.folderItems.collectAsStateWithLifecycle()
    val documentItems by viewModel.documentItems.collectAsStateWithLifecycle()
    val selectedDocument by viewModel.selectedDocument.collectAsStateWithLifecycle()
    val documentPages by viewModel.documentPages.collectAsStateWithLifecycle()
    val breadcrumb by viewModel.breadcrumb.collectAsStateWithLifecycle()
    val currentFolderId by viewModel.currentFolderId.collectAsStateWithLifecycle()
    val sortField by viewModel.sortField.collectAsStateWithLifecycle()
    val sortAscending by viewModel.sortAscending.collectAsStateWithLifecycle()

    var searchActive by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var sortMenuExpanded by remember { mutableStateOf(false) }
    var sortAnchorBounds by remember { mutableStateOf(Rect.Zero) }
    var showCreateFolderDialog by remember { mutableStateOf(false) }
    var newFolderName by remember { mutableStateOf("") }

    LaunchedEffect(Unit) { viewModel.open(null) }

    val visibleFolders = remember(folderItems, excludeFolderIds, searchQuery, sortField, sortAscending) {
        val q = searchQuery.trim()
        val filtered = folderItems.filter { it.id !in excludeFolderIds && (q.isEmpty() || it.name.contains(q, ignoreCase = true)) }
        val sorted = when (sortField) {
            LibrarySort.NAME -> filtered.sortedBy { it.name.lowercase() }
            LibrarySort.CREATED -> filtered.sortedBy { it.createdAt }
            LibrarySort.MODIFIED -> filtered.sortedBy { it.updatedAt }
            LibrarySort.SIZE -> filtered.sortedBy { it.sizeBytes }
            LibrarySort.PAGE_COUNT -> filtered.sortedBy { it.itemCount }
        }
        if (sortAscending) sorted else sorted.reversed()
    }

    val visibleDocuments = remember(documentItems, showDocuments, excludeDocumentIds, searchQuery, sortField, sortAscending) {
        if (!showDocuments) return@remember emptyList()
        val q = searchQuery.trim()
        val filtered = documentItems.filter { it.id !in excludeDocumentIds && (q.isEmpty() || it.name.contains(q, ignoreCase = true)) }
        val sorted = when (sortField) {
            LibrarySort.NAME -> filtered.sortedBy { it.name.lowercase() }
            LibrarySort.CREATED -> filtered.sortedBy { it.createdAt }
            LibrarySort.MODIFIED -> filtered.sortedBy { it.updatedAt }
            LibrarySort.SIZE -> filtered.sortedBy { it.sizeBytes }
            LibrarySort.PAGE_COUNT -> filtered.sortedBy { it.pageCount }
        }
        if (sortAscending) sorted else sorted.reversed()
    }

    val canConfirm = isCopy || when {
        selectedDocument != null -> selectedDocument?.id != currentSourceDocumentId
        !showDocuments -> currentFolderId != currentSourceFolderId
        else -> true
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.62f))
                .clickable(onClick = onDismiss)
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 8.dp, vertical = 10.dp),
            contentAlignment = Alignment.BottomCenter,
        ) {
            FrostedBackdropHost(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.88f),
            ) {
            Surface(
                shape = RoundedCornerShape(26.dp),
                color = Color(0xFF1C1C1E),
                modifier = Modifier
                    .fillMaxSize()
                    .clickable(enabled = false) {},
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    // Header row
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 20.dp, end = 10.dp, top = 16.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = title,
                            color = RsTokens.TextPrimary,
                            fontFamily = RsTokens.SecFontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 20.sp,
                            modifier = Modifier.weight(1f),
                        )
                        RsTooltipIconButton(
                            tooltip = if (searchActive) "Close search" else "Search",
                            onClick = {
                                searchActive = !searchActive
                                if (!searchActive) searchQuery = ""
                            },
                            size = 40.dp,
                        ) {
                            Icon(
                                painter = painterResource(if (searchActive) CoreUiR.drawable.ic_rs_close else CoreUiR.drawable.ic_rs_search),
                                contentDescription = null,
                                tint = RsTokens.TextPrimary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        if (!showDocuments && selectedDocument == null) {
                            RsTooltipIconButton(
                                tooltip = "Create folder",
                                onClick = {
                                    newFolderName = ""
                                    showCreateFolderDialog = true
                                },
                                size = 40.dp,
                            ) {
                                Icon(
                                    painter = painterResource(CoreUiR.drawable.ic_rs_create_folder),
                                    contentDescription = null,
                                    tint = RsTokens.TextPrimary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }

                    AnimatedVisibility(visible = searchActive) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = { Text("Search", color = RsTokens.TextSecondary) },
                            singleLine = true,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                    }

                    // Breadcrumb pill row
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        item(key = "root") {
                            BreadcrumbPillChip(
                                label = "Library",
                                active = breadcrumb.isEmpty() && selectedDocument == null,
                                onClick = { viewModel.open(null) },
                            )
                        }
                        itemsIndexed(breadcrumb, key = { _, folder -> folder.id }) { idx, folder ->
                            BreadcrumbPillChip(
                                label = folder.name,
                                active = idx == breadcrumb.lastIndex && selectedDocument == null,
                                onClick = { viewModel.open(folder.id) },
                            )
                        }
                    }

                    // Path breadcrumb bar
                    val pathSegments = remember(breadcrumb, selectedDocument) {
                        buildList {
                            addAll(breadcrumb.map { it.name })
                            selectedDocument?.let { add(it.name) }
                        }
                    }
                    RsBreadcrumbBar(
                        segments = pathSegments,
                        onSelectSegment = { idx ->
                            when {
                                idx < 0 -> viewModel.open(null)
                                idx < breadcrumb.size -> viewModel.open(breadcrumb[idx].id)
                                // Tapping the active document segment stays on the opened document
                            }
                        },
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )

                    // Right-aligned Sort bar (all 4 Library sort options + asc/desc)
                    if (selectedDocument == null) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(modifier = Modifier.onGloballyPositioned { sortAnchorBounds = it.boundsInRoot() }) {
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(50))
                                        .clickable { sortMenuExpanded = true }
                                        .padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        painter = painterResource(CoreUiR.drawable.ic_rs_sort_by),
                                        contentDescription = "Sort by",
                                        tint = RsTokens.TextSecondary,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(Modifier.width(5.dp))
                                    Text(
                                        text = PICKER_SORT_FIELDS.firstOrNull { it.first == sortField }?.second ?: "Name",
                                        color = RsTokens.TextSecondary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                }
                                FrostedDropdownMenu(
                                    expanded = sortMenuExpanded,
                                    onDismissRequest = { sortMenuExpanded = false },
                                    anchorBoundsInRoot = sortAnchorBounds,
                                    items = PICKER_SORT_FIELDS.map { (field, label) ->
                                        FrostedMenuItem(
                                            label = label,
                                            selected = sortField == field,
                                            onClick = { viewModel.setSortField(field) },
                                        )
                                    },
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .padding(horizontal = 4.dp)
                                    .width(1.dp)
                                    .height(14.dp)
                                    .background(RsTokens.Divider),
                            )
                            RsTooltipIconButton(
                                tooltip = if (sortAscending) "Sort ascending" else "Sort descending",
                                onClick = viewModel::toggleSortDirection,
                                size = 32.dp,
                            ) {
                                Icon(
                                    painter = painterResource(
                                        if (sortAscending) CoreUiR.drawable.ic_rs_sort_asc else CoreUiR.drawable.ic_rs_sort_desc,
                                    ),
                                    contentDescription = null,
                                    tint = RsTokens.TextSecondary,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }

                    // Folder / Document / Page list
                    LazyColumn(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentPadding = PaddingValues(bottom = 8.dp),
                    ) {
                        val openedDoc = selectedDocument
                        if (openedDoc != null) {
                            itemsIndexed(documentPages, key = { _, it -> "page_${it.id}" }) { idx, page ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 18.dp, vertical = 10.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(44.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(Color(0xFF2B2B2E)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        if (page.thumbnailUri != null) {
                                            AsyncImage(
                                                model = page.thumbnailUri,
                                                contentDescription = null,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier.fillMaxSize(),
                                            )
                                        } else {
                                            Icon(
                                                imageVector = Icons.Filled.Description,
                                                contentDescription = null,
                                                tint = RsTokens.TextSecondary,
                                                modifier = Modifier.size(22.dp),
                                            )
                                        }
                                    }
                                    Text(
                                        text = "Page ${page.rank}",
                                        color = RsTokens.TextPrimary,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.padding(start = 14.dp),
                                    )
                                }
                                if (idx < documentPages.lastIndex) {
                                    HorizontalDivider(
                                        modifier = Modifier.padding(start = 76.dp, end = 18.dp),
                                        thickness = 0.5.dp,
                                        color = RsTokens.Divider,
                                    )
                                }
                            }
                        } else {
                            itemsIndexed(visibleFolders, key = { _, it -> "folder_${it.id}" }) { idx, folder ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { viewModel.open(folder.id) }
                                        .padding(horizontal = 18.dp, vertical = 12.dp),
                                ) {
                                    RsFolderThumbStack(
                                        thumbnailUris = folder.thumbnailUris,
                                        modifier = Modifier.size(44.dp),
                                        cornerRadius = 10.dp,
                                    )
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(horizontal = 14.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        Text(
                                            text = folder.name,
                                            color = RsTokens.TextPrimary,
                                            fontSize = 16.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (folder.updatedAt > 0L) {
                                            Text(
                                                text = "Modified ${formatRelativeTime(folder.updatedAt)}",
                                                color = RsTokens.TextSecondary,
                                                fontSize = 12.5.sp,
                                                maxLines = 1,
                                            )
                                        }
                                    }
                                    Text(
                                        text = if (folder.itemCount == 1) "1 item" else "${folder.itemCount} items",
                                        color = RsTokens.TextSecondary,
                                        fontSize = 12.5.sp,
                                    )
                                }
                                if (idx < visibleFolders.lastIndex || visibleDocuments.isNotEmpty()) {
                                    HorizontalDivider(
                                        modifier = Modifier.padding(start = 76.dp, end = 18.dp),
                                        thickness = 0.5.dp,
                                        color = RsTokens.Divider,
                                    )
                                }
                            }

                            if (showDocuments) {
                                itemsIndexed(visibleDocuments, key = { _, it -> "doc_${it.id}" }) { idx, doc ->
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { viewModel.openDocument(doc) }
                                            .padding(horizontal = 18.dp, vertical = 12.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(44.dp)
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(Color(0xFF2B2B2E)),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            if (doc.thumbnailUri != null) {
                                                AsyncImage(
                                                    model = doc.thumbnailUri,
                                                    contentDescription = null,
                                                    contentScale = ContentScale.Crop,
                                                    modifier = Modifier.fillMaxSize(),
                                                )
                                            } else {
                                                Icon(
                                                    imageVector = Icons.Filled.Description,
                                                    contentDescription = null,
                                                    tint = RsTokens.TextSecondary,
                                                    modifier = Modifier.size(22.dp),
                                                )
                                            }
                                        }
                                        Column(
                                            modifier = Modifier
                                                .weight(1f)
                                                .padding(horizontal = 14.dp),
                                            verticalArrangement = Arrangement.spacedBy(2.dp),
                                        ) {
                                            Text(
                                                text = doc.name,
                                                color = RsTokens.TextPrimary,
                                                fontSize = 16.sp,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = "Modified ${formatRelativeTime(doc.updatedAt)}",
                                                color = RsTokens.TextSecondary,
                                                fontSize = 12.5.sp,
                                                maxLines = 1,
                                            )
                                        }
                                        Text(
                                            text = if (doc.pageCount == 1) "1 page" else "${doc.pageCount} pages",
                                            color = RsTokens.TextSecondary,
                                            fontSize = 12.5.sp,
                                        )
                                    }
                                    if (idx < visibleDocuments.lastIndex) {
                                        HorizontalDivider(
                                            modifier = Modifier.padding(start = 76.dp, end = 18.dp),
                                            thickness = 0.5.dp,
                                            color = RsTokens.Divider,
                                        )
                                    }
                                }
                            }

                            if (visibleFolders.isEmpty() && visibleDocuments.isEmpty()) {
                                item(key = "empty") {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 48.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = if (searchQuery.isNotBlank()) "No matching folders" else "No subfolders",
                                            color = RsTokens.TextSecondary,
                                            fontSize = 14.sp,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    HorizontalDivider(thickness = 0.5.dp, color = RsTokens.Divider)

                    // Bottom sticky action bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PickerStackedThumbnailBadge(
                            thumbnailUri = previewThumbnailUri,
                            count = selectedCount.coerceAtLeast(1),
                        )
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = onDismiss) {
                            Text(
                                text = "Cancel",
                                color = RsTokens.TextPrimary,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 15.sp,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        TextButton(
                            enabled = canConfirm,
                            onClick = {
                                val doc = selectedDocument
                                if (doc != null && onDocumentPicked != null) {
                                    onDocumentPicked(doc.id)
                                } else {
                                    onPicked(currentFolderId)
                                }
                            },
                        ) {
                            Text(
                                text = confirmLabel,
                                color = if (canConfirm) RsTokens.PrimaryBlue else RsTokens.TextSecondary.copy(alpha = 0.45f),
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp,
                            )
                        }
                    }
                }
            }
            }
        }
    }

    if (showCreateFolderDialog) {
        RsBottomDialog(
            title = "New folder",
            onDismissRequest = { showCreateFolderDialog = false },
            confirmLabel = "Create",
            confirmEnabled = newFolderName.isNotBlank(),
            onConfirm = {
                viewModel.createFolder(newFolderName)
                showCreateFolderDialog = false
            },
        ) {
            OutlinedTextField(
                value = newFolderName,
                onValueChange = { newFolderName = it },
                label = { Text("Folder name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun BreadcrumbPillChip(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = if (active) Color(0xFF3E3E42) else Color(0xFF2E2E30),
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            color = if (active) RsTokens.TextPrimary else RsTokens.TextSecondary,
            fontSize = 13.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun PickerStackedThumbnailBadge(
    thumbnailUri: Uri?,
    count: Int,
) {
    Box(modifier = Modifier.size(54.dp)) {
        if (count > 1) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .offset(x = 4.dp, y = (-4).dp)
                    .size(44.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xFF343438))
                    .border(1.dp, Color(0xFF48484D), RoundedCornerShape(10.dp)),
            )
        }
        Box(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .size(46.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFF2B2B2E))
                .border(1.dp, Color(0xFF3E3E42), RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
        ) {
            if (thumbnailUri != null) {
                AsyncImage(
                    model = thumbnailUri,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                RsFolderThumbStack(
                    thumbnailUris = emptyList(),
                    modifier = Modifier.fillMaxSize(),
                    cornerRadius = 10.dp,
                )
            }
        }
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .size(22.dp)
                .clip(CircleShape)
                .background(RsTokens.PrimaryBlue),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = count.toString(),
                color = Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}
