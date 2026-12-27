package com.redisense.rediscan.feature.library

import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material3.Icon
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.redisense.rediscan.core.ui.RsSelectionCircle
import com.redisense.rediscan.core.ui.RsSineInOut80
import com.redisense.rediscan.core.ui.R as CoreUiR
import androidx.compose.ui.res.painterResource
import coil3.compose.AsyncImage
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image

/** Paper aspect ratio (~1:1.41, ISO 216) — a squashed-to-square crop reads wrong instantly (DESIGN_PROMPT.md §2). */
private const val PAGE_ASPECT_RATIO = 1f / 1.41f
private val THUMBNAIL_WIDTH = 56.dp

// Mirrors app module's RediScanColors.DarkAmber/LightAmber (app/ui/theme/Color.kt) — duplicated,
// not shared, since feature/library can't depend on the app module. Keep these two in sync if
// design ever republishes the conflict-amber token.
internal val NewItemBadgeAccent = Color(0xFFD6642F)

private val DarkAmberColor = Color(0xFFEBA941)
private val LightAmberColor = Color(0xFFA36000)

@Composable
private fun conflictAmberColor(): Color = if (isSystemInDarkTheme()) DarkAmberColor else LightAmberColor

/**
 * One Library row — a Folder or a Document, visually distinguished by
 * whether the thumbnail carries the corner-bracket frame (folders "are
 * identified by what's in them", per DESIGN_PROMPT.md §2, so the frame
 * marks "this thumbnail was found by recursing," not the row's own page).
 */
@Composable
fun LibraryRowItem(
    thumbnailUri: Uri?,
    name: String,
    identityLine: String, // e.g. "24 pages · 18.4 MB" or "3 folders · 12 docs"
    timeLine: String, // e.g. "Modified 2 days ago"
    isFolder: Boolean,
    isNew: Boolean = false,
    isHighlighted: Boolean = false,
    selected: Boolean,
    selectionMode: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    hasConflict: Boolean = false,
    isRecovered: Boolean = false,
    isSyncing: Boolean = false,
    syncFraction: Float? = null,
    isOffline: Boolean = false,
    isNotDownloaded: Boolean = false,
    showDivider: Boolean = true,
    thumbnailUris: List<Uri> = listOfNotNull(thumbnailUri),
    trailingContent: (@Composable () -> Unit)? = null,
) {
    val rowBg by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
        animationSpec = tween(180),
        label = "libraryRowSelectedBg",
    )
    val highlightAlpha by animateFloatAsState(
        targetValue = if (isHighlighted) 0.22f else 0f,
        animationSpec = tween(durationMillis = if (isHighlighted) 160 else 800),
        label = "libraryRowHighlight",
    )
    Column {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .semantics { if (selectionMode) this.selected = selected }
            .background(rowBg)
            .background(NewItemBadgeAccent.copy(alpha = highlightAlpha))
            .then(
                if (onLongClick != null) {
                    Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick)
                } else {
                    Modifier.clickable(onClick = onClick)
                },
            )
            // Equal inset on each side of the divider keeps the visible row gap symmetric.
            .padding(horizontal = 16.dp, vertical = 2.5.dp),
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

        RowThumbnail(thumbnailUri = thumbnailUri, thumbnailUris = thumbnailUris, isFolder = isFolder, isRecovered = isRecovered)

        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = name,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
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
            Text(
                text = identityLine,
                style = MaterialTheme.typography.bodySmall,
                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = timeLine,
                style = MaterialTheme.typography.bodySmall,
                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        RowStatusIndicator(
            isSyncing = isSyncing,
            syncFraction = syncFraction,
            isOffline = isOffline,
            hasConflict = hasConflict,
            isNotDownloaded = isNotDownloaded,
        )

        AnimatedVisibility(
            visible = !selectionMode && trailingContent != null,
            enter = fadeIn(tween(180, easing = RsSineInOut80)) + scaleIn(initialScale = 0.85f, animationSpec = tween(180)),
            exit = fadeOut(tween(140)) + scaleOut(targetScale = 0.85f, animationSpec = tween(140)),
        ) {
            trailingContent?.invoke()
        }
    }
    if (showDivider) {
        HorizontalDivider(Modifier.padding(horizontal = 16.dp), thickness = 0.5.dp, color = LibraryOutline)
    }
    }
}

/**
 * Right-edge status slot — at most one shown at a time, same precedence order as the design's
 * own markup (syncing, offline, conflict, not-downloaded). isSyncing/isOffline are a best-effort
 * approximation (see LibraryScreen's decoratedRows comment) — "this row has unpushed local
 * changes," not literally "this row's blob is uploading this instant."
 */
@Composable
private fun RowStatusIndicator(
    isSyncing: Boolean,
    syncFraction: Float? = null,
    isOffline: Boolean,
    hasConflict: Boolean,
    isNotDownloaded: Boolean,
) {
    val showProgress = isSyncing || syncFraction != null
    if (!showProgress && !isOffline && !hasConflict && !isNotDownloaded) return
    val statusLabel = when {
        syncFraction != null -> "Syncing ${(syncFraction * 100).toInt().coerceIn(0, 100)}%"
        isSyncing -> "Sync pending"
        isOffline -> "Offline changes pending"
        hasConflict -> "Sync conflict"
        else -> "Download pending"
    }
    Box(modifier = Modifier.size(16.dp).semantics { contentDescription = statusLabel }, contentAlignment = Alignment.Center) {
        when {
            syncFraction != null -> CircularProgressIndicator(
                progress = { syncFraction.coerceIn(0.05f, 1f) },
                modifier = Modifier.size(14.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.outlineVariant,
            )
            isSyncing -> CircularProgressIndicator(
                modifier = Modifier.size(13.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.primary,
            )
            isOffline -> Box(Modifier.size(7.dp).background(MaterialTheme.colorScheme.onSurfaceVariant, CircleShape))
            hasConflict -> Box(Modifier.size(8.dp).background(conflictAmberColor(), CircleShape))
            isNotDownloaded -> Icon(Icons.Filled.FileDownload, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Grid-view card — same thumbnail treatment as [LibraryRowItem], stacked above name/identityLine instead of beside it. */
@Composable
fun LibraryGridItem(
    thumbnailUri: Uri?,
    name: String,
    identityLine: String,
    isFolder: Boolean,
    isNew: Boolean = false,
    isHighlighted: Boolean = false,
    selected: Boolean,
    selectionMode: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    isRecovered: Boolean = false,
    hasConflict: Boolean = false,
    isSyncing: Boolean = false,
    syncFraction: Float? = null,
    isOffline: Boolean = false,
    isNotDownloaded: Boolean = false,
    thumbnailUris: List<Uri> = listOfNotNull(thumbnailUri),
    trailingContent: (@Composable () -> Unit)? = null,
) {
    val gridBg by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.primaryContainer else LibrarySurface,
        animationSpec = tween(180),
        label = "libraryGridSelectedBg",
    )
    val highlightAlpha by animateFloatAsState(
        targetValue = if (isHighlighted) 0.22f else 0f,
        animationSpec = tween(durationMillis = if (isHighlighted) 160 else 800),
        label = "libraryGridHighlight",
    )
    val thumbScale by animateFloatAsState(
        targetValue = if (selected) 0.94f else 1f,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 420f),
        label = "libraryGridThumbScale",
    )
    Column(
        modifier = modifier
            .semantics { if (selectionMode) this.selected = selected }
            .clip(RoundedCornerShape(18.dp))
            .background(gridBg)
            .background(NewItemBadgeAccent.copy(alpha = highlightAlpha))
            .then(
                if (onLongClick != null) {
                    Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick)
                } else {
                    Modifier.clickable(onClick = onClick)
                },
            )
            .padding(6.dp),
    ) {
        Box {
            RowThumbnail(
                thumbnailUri = thumbnailUri,
                thumbnailUris = thumbnailUris,
                isFolder = isFolder,
                modifier = Modifier.fillMaxWidth().graphicsLayer {
                    scaleX = thumbScale
                    scaleY = thumbScale
                },
                width = null, // fill the grid cell's own width instead of RowThumbnail's LIST-sized default
                isRecovered = isRecovered,
                previewAspect = 0.92f,
            )
            androidx.compose.animation.AnimatedVisibility(
                visible = selectionMode,
                enter = scaleIn(spring(dampingRatio = 0.68f, stiffness = 460f)) + fadeIn(tween(150)),
                exit = scaleOut(tween(140)) + fadeOut(tween(120)),
                modifier = Modifier.align(Alignment.TopEnd).padding(6.dp),
            ) {
                RsSelectionCircle(
                    selected = selected,
                    size = 22.dp,
                    unselectedBg = Color.Black.copy(alpha = 0.42f),
                    unselectedStroke = Color.White.copy(alpha = 0.85f),
                )
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(top = 6.dp, start = 2.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = name,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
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
                Text(
                    text = identityLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            RowStatusIndicator(
            isSyncing = isSyncing,
            syncFraction = syncFraction,
            isOffline = isOffline,
            hasConflict = hasConflict,
            isNotDownloaded = isNotDownloaded,
        )
            if (trailingContent != null) {
                Box(modifier = Modifier.size(32.dp), contentAlignment = Alignment.Center) {
                    trailingContent.invoke()
                }
            }
        }
    }
}

/**
 * Count-driven real-thumbnail folder stack (0..3 cards, modeled after camera TrayStack).
 * - 0 thumbs: single sleek dark card with centered ic_rs_folder
 * - 1 thumb: single crisp rounded card
 * - 2 thumbs: 2 stacked cards (depth 1 dimmed 0.18f + front card)
 * - 3+ thumbs: 3 stacked cards (depth 2 dimmed 0.30f, depth 1 dimmed 0.16f, depth 0 crisp front)
 */
@Composable
internal fun RsFolderThumbStack(
    thumbnailUris: List<Uri>,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 10.dp,
    isRecovered: Boolean = false,
) {
    val shown = thumbnailUris.take(3)
    Box(modifier = modifier) {
        if (shown.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(cornerRadius))
                    .background(Color(0xFF222225))
                    .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(cornerRadius)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(CoreUiR.drawable.ic_rs_folder),
                    contentDescription = null,
                    tint = Color(0xFFA3A3A7),
                    modifier = Modifier.fillMaxSize(0.46f),
                )
            }
        } else {
            val count = shown.size
            // Render back-to-front: depth = count - 1 down to 0
            for (depth in (count - 1) downTo 0) {
                val uri = shown[depth]
                val scale = 1f - depth * 0.06f
                val offsetDp = (depth * 4).dp
                val scrimAlpha = when (depth) {
                    2 -> 0.30f
                    1 -> if (count == 2) 0.18f else 0.16f
                    else -> 0f
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .offset(x = offsetDp, y = (-offsetDp))
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                        }
                        .clip(RoundedCornerShape(cornerRadius))
                        .background(Color(0xFF1C1C1E))
                        .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(cornerRadius)),
                ) {
                    AsyncImage(
                        model = uri,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                    if (scrimAlpha > 0f) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black.copy(alpha = scrimAlpha)),
                        )
                    }
                }
            }
        }
        if (isRecovered) {
            val badgeColor = conflictAmberColor()
            Canvas(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = (-2).dp, y = (-2).dp)
                    .size(10.dp),
            ) {
                val stroke = Stroke(width = 2.dp.toPx())
                drawLine(badgeColor, Offset(size.width, 0f), Offset(size.width, size.height), stroke.width)
                drawLine(badgeColor, Offset(0f, size.height), Offset(size.width, size.height), stroke.width)
            }
        }
    }
}

@Composable
private fun RowThumbnail(
    thumbnailUri: Uri?,
    isFolder: Boolean,
    modifier: Modifier = Modifier,
    thumbnailUris: List<Uri> = listOfNotNull(thumbnailUri),
    width: Dp? = THUMBNAIL_WIDTH,
    isRecovered: Boolean = false,
    previewAspect: Float = PAGE_ASPECT_RATIO,
) {
    val outerSizeMod = if (width != null) {
        Modifier.width(width).height(width / previewAspect)
    } else {
        Modifier.fillMaxWidth().aspectRatio(previewAspect)
    }
    Box(modifier = modifier.then(outerSizeMod), contentAlignment = Alignment.Center) {
        if (isFolder) {
            RsFolderThumbStack(
                thumbnailUris = thumbnailUris,
                modifier = Modifier.fillMaxSize(if (width != null) 0.92f else 0.90f),
                cornerRadius = 10.dp,
                isRecovered = isRecovered,
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .shadow(elevation = 1.dp, shape = RoundedCornerShape(3.dp))
                    .clip(RoundedCornerShape(3.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(3.dp)),
                contentAlignment = Alignment.Center,
            ) {
                if (thumbnailUri != null) {
                    AsyncImage(
                        model = thumbnailUri,
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    CornerBracketPlaceholder()
                }
            }
        }
    }
}

@Composable
private fun CornerBracketPlaceholder(modifier: Modifier = Modifier) {
    val color = MaterialTheme.colorScheme.outline
    Canvas(modifier = modifier.size(20.dp)) { drawCornerBrackets(color, strokeWidthPx = 2.dp.toPx(), armLengthPx = 6.dp.toPx()) }
}

internal fun androidx.compose.ui.graphics.drawscope.DrawScope.drawCornerBrackets(
    color: Color,
    strokeWidthPx: Float,
    armLengthPx: Float,
    inset: Float = 0f,
) {
    val stroke = Stroke(width = strokeWidthPx)
    val w = size.width - inset * 2
    val h = size.height - inset * 2
    val corners = listOf(
        Offset(inset, inset) to listOf(Offset(inset + armLengthPx, inset), Offset(inset, inset + armLengthPx)),
        Offset(inset + w, inset) to listOf(Offset(inset + w - armLengthPx, inset), Offset(inset + w, inset + armLengthPx)),
        Offset(inset, inset + h) to listOf(Offset(inset + armLengthPx, inset + h), Offset(inset, inset + h - armLengthPx)),
        Offset(inset + w, inset + h) to listOf(Offset(inset + w - armLengthPx, inset + h), Offset(inset + w, inset + h - armLengthPx)),
    )
    for ((corner, arms) in corners) {
        for (arm in arms) drawLine(color, corner, arm, strokeWidth = stroke.width)
    }
}
