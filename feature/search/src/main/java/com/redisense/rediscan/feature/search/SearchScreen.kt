package com.redisense.rediscan.feature.search

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.ui.graphics.luminance
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import com.redisense.rediscan.core.ui.RsGroupedCard
import com.redisense.rediscan.core.ui.RsInsetDivider
import com.redisense.rediscan.core.ui.RsSectionHeader
import com.redisense.rediscan.core.ui.RsTokens
import com.redisense.rediscan.core.ui.R as CoreUiR
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import coil3.compose.AsyncImage
import com.redisense.rediscan.core.imaging.EnhanceMode
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(
    onNavigateBack: () -> Unit,
    onNavigateToDocument: (String) -> Unit,
    onNavigateToPage: (documentId: String, pageId: String, query: String) -> Unit,
    onNavigateToFolder: (String) -> Unit,
    viewModel: SearchViewModel = hiltViewModel(),
    embedded: Boolean = false,
    queryOverride: String? = null,
) {
    val query by viewModel.query.collectAsState()
    LaunchedEffect(queryOverride) { queryOverride?.let(viewModel::onQueryChanged) }
    val filters by viewModel.filters.collectAsState()
    val results by viewModel.results.collectAsState()
    val matchingFolders by viewModel.matchingFolders.collectAsState()
    val stillProcessingCount by viewModel.stillProcessingCount.collectAsState()
    val ocrBackfill by viewModel.ocrBackfill.collectAsState()
    val selectedFolderName by viewModel.selectedFolderName.collectAsState()
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val dismissKeyboardAndFocus = {
        focusManager.clearFocus()
        keyboard?.hide()
    }

    var showDatePicker by remember { mutableStateOf(false) }
    var showFolderPicker by remember { mutableStateOf(false) }
    var collapsedDocIds by rememberSaveable { mutableStateOf(emptySet<String>()) }

    val content: @Composable (PaddingValues) -> Unit = { padding ->
        Column(modifier = Modifier.fillMaxSize().background(RsTokens.OledBlack).padding(padding)) {
            if (!embedded) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                IconButton(onClick = onNavigateBack) {
                    Icon(
                        painter = painterResource(CoreUiR.drawable.ic_rs_back),
                        contentDescription = "Back",
                        tint = RsTokens.TextPrimary,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .clip(CircleShape)
                        .background(color = RsTokens.CardSurface)
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                ) {
                    Icon(
                        painter = painterResource(CoreUiR.drawable.ic_rs_search),
                        contentDescription = null,
                        tint = RsTokens.TextSecondary,
                        modifier = Modifier.size(20.dp),
                    )
                    OutlinedTextField(
                        value = query,
                        onValueChange = viewModel::onQueryChanged,
                        singleLine = true,
                        placeholder = { Text("Search scans", color = RsTokens.TextSecondary) },
                        colors = OutlinedTextFieldDefaults.colors(
                            unfocusedBorderColor = Color.Transparent,
                            focusedBorderColor = Color.Transparent,
                            focusedTextColor = RsTokens.TextPrimary,
                            unfocusedTextColor = RsTokens.TextPrimary,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { viewModel.onQueryChanged("") }, modifier = Modifier.size(32.dp)) {
                            Icon(
                                painter = painterResource(CoreUiR.drawable.ic_rs_close),
                                contentDescription = "Clear search",
                                tint = RsTokens.TextSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }

            }
            Row(
                // Real bug, found via on-device screenshot diff: 6 chips overflow 1080px width
                // with no scroll — the squeezed-off-screen chip(s) wrapped their label text and
                // grew tall, ballooning the whole Row's height and pushing everything below it
                // far down the screen. horizontalScroll lets each chip render at its natural
                // width instead.
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(labelColor = searchCanvasForeground(MaterialTheme.colorScheme.onSurfaceVariant)),
                    selected = filters.hasText == true,
                    onClick = { viewModel.onHasTextFilterChanged(if (filters.hasText == true) null else true) },
                    label = { Text("Has text") },
                )
                FilterChip(
                    colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(labelColor = searchCanvasForeground(MaterialTheme.colorScheme.onSurfaceVariant)),
                    selected = filters.hasText == false,
                    onClick = { viewModel.onHasTextFilterChanged(if (filters.hasText == false) null else false) },
                    label = { Text("No text") },
                )
                FilterChip(
                    colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(labelColor = searchCanvasForeground(MaterialTheme.colorScheme.onSurfaceVariant)),
                    selected = filters.dateFrom != null || filters.dateTo != null,
                    onClick = {
                        if (filters.dateFrom != null || filters.dateTo != null) viewModel.clearDateRange() else showDatePicker = true
                    },
                    label = { Text(formatDateRangeLabel(filters.dateFrom, filters.dateTo)) },
                )
                FilterChip(
                    colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(labelColor = searchCanvasForeground(MaterialTheme.colorScheme.onSurfaceVariant)),
                    selected = filters.folderId != null,
                    onClick = {
                        if (filters.folderId != null) viewModel.onFolderFilterSelected(null) else showFolderPicker = true
                    },
                    label = { Text(selectedFolderName ?: "Folder") },
                )
                for (mode in EnhanceMode.entries.sortedBy(EnhanceMode::displayOrder)) {
                    FilterChip(
                    colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(labelColor = searchCanvasForeground(MaterialTheme.colorScheme.onSurfaceVariant)),
                        selected = filters.enhanceMode == mode,
                        onClick = { viewModel.onEnhanceModeFilterChanged(if (filters.enhanceMode == mode) null else mode) },
                        label = { Text(mode.name.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }) },
                    )
                }
            }

            when {
                query.isBlank() && ocrBackfill != null -> OcrBackfillFullScreen(ocrBackfill!!)
                query.isBlank() -> EmptyState(text = "Search for text in your scans")
                else -> {
                    if (stillProcessingCount > 0) ProcessingBanner(stillProcessingCount)
                    if (results.isEmpty() && matchingFolders.isEmpty()) {
                        EmptyState(text = "No results")
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(results, key = { it.docId }) { group ->
                                val collapsed = group.docId in collapsedDocIds
                                DocumentResultGroup(
                                    group = group,
                                    collapsed = collapsed,
                                    onToggleCollapse = {
                                        collapsedDocIds = if (collapsed) {
                                            collapsedDocIds - group.docId
                                        } else {
                                            collapsedDocIds + group.docId
                                        }
                                    },
                                    onHeaderClick = {
                                        dismissKeyboardAndFocus()
                                        onNavigateToDocument(group.docId)
                                    },
                                    onPageClick = { pageId ->
                                        dismissKeyboardAndFocus()
                                        onNavigateToPage(group.docId, pageId, query)
                                    },
                                )
                            }
                            if (matchingFolders.isNotEmpty()) {
                                item(key = "folders-header") {
                                    RsSectionHeader("Folders")
                                }
                                item(key = "folders-card") {
                                    RsGroupedCard {
                                        matchingFolders.forEachIndexed { idx, folder ->
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clickable {
                                                        dismissKeyboardAndFocus()
                                                        onNavigateToFolder(folder.id)
                                                    }
                                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                            ) {
                                                Icon(
                                                    painter = painterResource(CoreUiR.drawable.ic_rs_folder),
                                                    contentDescription = null,
                                                    tint = RsTokens.TextSecondary,
                                                    modifier = Modifier.size(20.dp),
                                                )
                                                Text(folder.name, color = RsTokens.TextPrimary)
                                            }
                                            if (idx < matchingFolders.lastIndex) RsInsetDivider()
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (embedded) content(PaddingValues()) else Scaffold { padding -> content(padding) }

    if (showDatePicker) {
        val pickerState = rememberDateRangePickerState(
            initialSelectedStartDateMillis = filters.dateFrom,
            initialSelectedEndDateMillis = filters.dateTo,
        )
        AlertDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.onDateRangeChanged(pickerState.selectedStartDateMillis, pickerState.selectedEndDateMillis)
                    showDatePicker = false
                }) { Text("Apply") }
            },
            dismissButton = { TextButton(onClick = { showDatePicker = false }) { Text("Cancel") } },
            text = { DateRangePicker(state = pickerState, modifier = Modifier.width(360.dp).height(480.dp)) },
        )
    }

    if (showFolderPicker) {
        val folderPickerQuery by viewModel.folderPickerQuery.collectAsState()
        val folderPickerResults by viewModel.folderPickerResults.collectAsState()
        AlertDialog(
            onDismissRequest = { showFolderPicker = false },
            title = { Text("Filter by folder") },
            text = {
                Column {
                    OutlinedTextField(
                        value = folderPickerQuery,
                        onValueChange = viewModel::onFolderPickerQueryChanged,
                        singleLine = true,
                        placeholder = { Text("Folder name") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    LazyColumn(modifier = Modifier.fillMaxWidth().height(280.dp)) {
                        items(folderPickerResults, key = { it.id }) { folder ->
                            Text(
                                folder.name,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        viewModel.onFolderFilterSelected(folder)
                                        showFolderPicker = false
                                    }
                                    .padding(vertical = 12.dp),
                            )
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showFolderPicker = false }) { Text("Close") } },
        )
    }
}

private fun formatDateRangeLabel(from: Long?, to: Long?): String {
    if (from == null && to == null) return "Date range"
    val fmt = SimpleDateFormat("d MMM", Locale.getDefault())
    val fromText = from?.let(::Date)?.let(fmt::format) ?: "…"
    val toText = to?.let(::Date)?.let(fmt::format) ?: "…"
    return "$fromText–$toText"
}

@Composable
private fun EmptyState(text: String) {
    Box(modifier = Modifier.fillMaxSize().padding(32.dp)) {
        Text(text, color = searchCanvasForeground(MaterialTheme.colorScheme.onSurfaceVariant))
    }
}

/** Persistent rounded-rect note shown above results, not just an empty-state substitute — search stays honest about what it hasn't indexed yet even when other results are already showing. */
@Composable
private fun ProcessingBanner(count: Int) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 12.dp, vertical = 9.dp),
    ) {
        Text(
            "$count page${if (count == 1) "" else "s"} still being processed — results will keep filling in",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** First-launch OCR backfill on an imported library — shown instead of the plain "search for text" prompt while there's a lot to index and no query typed yet. */
@Composable
private fun OcrBackfillFullScreen(state: OcrBackfillUiState) {
    Column(
        modifier = Modifier.fillMaxSize().padding(40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier.size(88.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator(modifier = Modifier.size(36.dp), strokeWidth = 4.dp)
        }
        Box(modifier = Modifier.padding(top = 20.dp)) {
            Text("Finishing text recognition", style = MaterialTheme.typography.titleMedium)
        }
        Box(modifier = Modifier.padding(top = 8.dp)) {
            Text(
                "${state.indexed} of ${state.total} pages indexed for search. This runs once, in the background, after importing an existing library — search stays honest about what it hasn't seen yet.",
                style = MaterialTheme.typography.bodyMedium,
                color = searchCanvasForeground(MaterialTheme.colorScheme.onSurfaceVariant),
                textAlign = TextAlign.Center,
            )
        }
        LinearProgressIndicator(
            progress = { state.fraction },
            modifier = Modifier.fillMaxWidth().padding(top = 20.dp),
        )
    }
}

@Composable
private fun DocumentResultGroup(
    group: GroupedSearchResult,
    collapsed: Boolean,
    onToggleCollapse: () -> Unit,
    onHeaderClick: () -> Unit,
    onPageClick: (pageId: String) -> Unit,
) {
    RsGroupedCard {
        if (group.isNameMatch) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onHeaderClick)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AsyncImage(
                    model = group.hits.firstOrNull()?.thumbnailUri,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .width(52.dp)
                        .height(68.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF1E2026))
                        .border(0.5.dp, Color(0xFF2E3138), RoundedCornerShape(8.dp)),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        group.docName,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = RsTokens.TextPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "${group.totalPageCount} page${if (group.totalPageCount == 1) "" else "s"}",
                        fontSize = 12.sp,
                        color = RsTokens.TextSecondary,
                    )
                }
            }
            return@RsGroupedCard
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                group.docName,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = RsTokens.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .clickable(onClick = onHeaderClick)
                    .padding(vertical = 6.dp),
            )
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onToggleCollapse)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    "${group.hits.size} page${if (group.hits.size == 1) "" else "s"}",
                    fontSize = 12.sp,
                    color = RsTokens.TextSecondary,
                )
                Icon(
                    imageVector = if (collapsed) Icons.Filled.ExpandMore else Icons.Filled.ExpandLess,
                    contentDescription = if (collapsed) "Expand ${group.docName}" else "Collapse ${group.docName}",
                    tint = RsTokens.TextSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        if (!collapsed) {
        RsInsetDivider()
        group.hits.forEachIndexed { idx, hit ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onPageClick(hit.pageId) }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                AsyncImage(
                    model = hit.thumbnailUri,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .width(52.dp)
                        .height(68.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF1E2026))
                        .border(0.5.dp, Color(0xFF2E3138), RoundedCornerShape(8.dp)),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        "Page ${hit.pageNumber}",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = RsTokens.TextSecondary,
                    )
                    SearchSnippetText(formatSearchSnippet(hit.snippet))
                }
            }
            if (idx < group.hits.lastIndex) RsInsetDivider()
        }
        }
    }
}

private fun normalizeSnippetLine(line: String): String =
    line.replace("**", "")
        .trim()
        .trim('…')
        .removePrefix("...")
        .removeSuffix("...")
        .trim()
        .replace(Regex("\\s+"), " ")
        .lowercase()

internal fun formatSearchSnippet(raw: String): String {
    val lines = raw.split(Regex("\\r?\\n"))
        .map { it.trim() }
        .filter { it.isNotEmpty() }
    if (lines.isEmpty()) return ""

    val deduped = mutableListOf<String>()
    for (line in lines) {
        val prev = deduped.lastOrNull()
        if (prev == null) {
            deduped.add(line)
            continue
        }
        val normPrev = normalizeSnippetLine(prev)
        val normCurr = normalizeSnippetLine(line)
        val isDupOrPrefix = normCurr.isNotEmpty() && normPrev.isNotEmpty() &&
            (normCurr == normPrev || normPrev.startsWith(normCurr))
        if (isDupOrPrefix) {
            val currHighlighted = line.contains("**")
            val prevHighlighted = prev.contains("**")
            val prevEllipsis = prev.startsWith("…") || prev.startsWith("...")
            val currEllipsis = line.startsWith("…") || line.startsWith("...")
            val preferCurr = (currHighlighted && !prevHighlighted) ||
                (currHighlighted == prevHighlighted && prevEllipsis && !currEllipsis && normCurr == normPrev) ||
                (currHighlighted == prevHighlighted && !(currEllipsis && !prevEllipsis) && line.length > prev.length)
            if (preferCurr) {
                deduped[deduped.lastIndex] = line
            }
        } else {
            deduped.add(line)
        }
    }

    val joined = deduped.joinToString(" · ")
    return if (joined.startsWith("…") && joined.replace("**", "").length <= 28) {
        joined.removePrefix("…").trimStart()
    } else {
        joined
    }
}

/** `snippet()`'s `**bold**` markers mark the matched term — highlighted with both a colored
 * background chip (design spec, RediScan.dc.html §6 Search: tinted-accent pill, not just bold)
 * and bold weight (explicitly requested in addition to color). */
@Composable
private fun SearchSnippetText(snippet: String) {
    val parts = snippet.split("**")
    val highlightStyle = SpanStyle(
        fontWeight = FontWeight.SemiBold,
        color = RsTokens.TextPrimary,
        background = RsTokens.PrimaryBlue.copy(alpha = 0.28f),
    )
    val annotated = buildAnnotatedString {
        for ((index, part) in parts.withIndex()) {
            if (index % 2 == 1) withStyle(highlightStyle) { append(part) } else append(part)
        }
    }
    Text(
        annotated,
        fontSize = 13.sp,
        lineHeight = 19.sp,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
        color = Color(0xFFC4C7CE),
    )
}

// Search has no dependency on feature/library; keep this contrast-only canvas guard local.
private fun searchCanvasForeground(preferred: Color): Color =
    if ((preferred.luminance() + 0.05f) / (Color(0xFF141518).luminance() + 0.05f) >= 4.5f) preferred else Color(0xFFF3F3F6)
