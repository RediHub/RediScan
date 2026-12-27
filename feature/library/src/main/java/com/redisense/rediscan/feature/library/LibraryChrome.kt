package com.redisense.rediscan.feature.library

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.ui.res.painterResource
import com.redisense.rediscan.core.ui.RsTooltipIconButton
import com.redisense.rediscan.core.ui.R as CoreUiR
import androidx.compose.material3.*
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import com.redisense.rediscan.core.ui.FrostedDropdownMenu
import com.redisense.rediscan.core.ui.FrostedMenuItem
import com.redisense.rediscan.core.ui.RsSineInOut80
import com.redisense.rediscan.core.ui.RsTokens
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val LibraryCanvas = RsTokens.OledBlack
internal val LibrarySurface = RsTokens.CardSurface
internal val LibraryElevatedSurface = RsTokens.SurfaceElevated
internal val LibraryOutline = RsTokens.Divider
internal val LibraryText = RsTokens.TextPrimary
internal val LibraryMutedText = RsTokens.TextSecondary

/** Scoped dark OLED theme wrapper for library destinations. */
@Composable
internal fun LibraryChrome(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = MaterialTheme.colorScheme.copy(
            primary = RsTokens.PrimaryBlue,
            onPrimary = RsTokens.TextPrimary,
            primaryContainer = RsTokens.PrimaryContainer,
            onPrimaryContainer = RsTokens.OnPrimaryContainer,
            secondary = RsTokens.PrimaryBlueHigh,
            onSecondary = RsTokens.OledBlack,
            secondaryContainer = RsTokens.PrimaryContainer,
            onSecondaryContainer = RsTokens.OnPrimaryContainer,
            error = RsTokens.ErrorRed,
            onError = RsTokens.OledBlack,
            background = LibraryCanvas,
            onBackground = LibraryText,
            surface = LibrarySurface,
            surfaceDim = LibraryCanvas,
            surfaceBright = LibraryElevatedSurface,
            surfaceVariant = LibraryElevatedSurface,
            surfaceContainerLowest = LibraryCanvas,
            surfaceContainerLow = LibrarySurface,
            surfaceContainer = LibrarySurface,
            surfaceContainerHigh = LibraryElevatedSurface,
            surfaceContainerHighest = LibraryElevatedSurface,
            onSurface = LibraryText,
            onSurfaceVariant = LibraryMutedText,
            outline = LibraryOutline,
            outlineVariant = LibraryOutline,
        ),
    ) {
        CompositionLocalProvider(LocalContentColor provides LibraryText, content = content)
    }
}

/** Retain the wallpaper hue, lifting only accents that would disappear on the neutral canvas. */
private fun canvasAccent(preferred: Color): Color {
    for (step in 0..20) {
        val candidate = lerp(preferred, Color.White, step / 20f)
        if ((candidate.luminance() + 0.05f) / (LibraryCanvas.luminance() + 0.05f) >= 4.5f) return candidate
    }
    return Color.White
}

@Composable
internal fun LibraryToolbar(
    title: @Composable () -> Unit,
    viewMode: LibraryViewMode,
    onNewFolder: () -> Unit,
    onImport: () -> Unit,
    onSignatures: () -> Unit,
    onToggleView: () -> Unit,
    applyStatusBarInsets: Boolean = true,
) {
    Row(
        Modifier.fillMaxWidth()
            .then(if (applyStatusBarInsets) Modifier.statusBarsPadding() else Modifier)
            .padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f)) { title() }
        RsTooltipIconButton(tooltip = "Create folder", onClick = onNewFolder) {
            Icon(painter = painterResource(CoreUiR.drawable.ic_rs_create_folder), contentDescription = null)
        }
        RsTooltipIconButton(tooltip = "Import", onClick = onImport) {
            Icon(painter = painterResource(CoreUiR.drawable.ic_rs_import), contentDescription = null)
        }
        RsTooltipIconButton(tooltip = "Signatures", onClick = onSignatures) {
            Icon(painter = painterResource(CoreUiR.drawable.ic_rs_signature), contentDescription = null)
        }
        RsTooltipIconButton(
            tooltip = if (viewMode == LibraryViewMode.LIST) "Grid view" else "List view",
            onClick = onToggleView,
        ) {
            Icon(
                painter = painterResource(
                    if (viewMode == LibraryViewMode.LIST) CoreUiR.drawable.ic_rs_grid else CoreUiR.drawable.ic_rs_list,
                ),
                contentDescription = null,
            )
        }
    }
}

/** The same search control stays mounted while the toolbar collapses and the IME opens. */
@Composable
internal fun LibrarySearchInput(
    active: Boolean,
    query: String,
    onQueryChange: (String) -> Unit,
    onActivate: () -> Unit,
    onClose: () -> Unit,
    enabled: Boolean = true,
) {
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var wasActive by rememberSaveable { mutableStateOf(active) }
    LaunchedEffect(active) {
        if (active && !wasActive) {
            focusRequester.requestFocus()
            keyboard?.show()
        } else if (!active) {
            focusManager.clearFocus()
            keyboard?.hide()
        }
        wasActive = active
    }
    Row(
        Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
            .fillMaxWidth().heightIn(min = 44.dp)
            .clip(RoundedCornerShape(22.dp)).background(LibrarySurface)
            .border(0.5.dp, LibraryOutline, RoundedCornerShape(22.dp))
            .clickable(enabled = !active && enabled, role = Role.Button, onClick = onActivate)
            .semantics(mergeDescendants = true) { contentDescription = "Search documents" }
            .padding(end = 6.dp)
            .testTag("library-search-field"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = if (active) onClose else onActivate, enabled = enabled, modifier = Modifier.size(44.dp).testTag("library-search-leading-action")) {
            Icon(
                painter = painterResource(if (active) CoreUiR.drawable.ic_rs_back else CoreUiR.drawable.ic_rs_search),
                contentDescription = if (active) "Close search" else null,
                tint = LibraryMutedText,
                modifier = Modifier.size(20.dp),
            )
        }
        BasicTextField(
            value = query,
            onValueChange = onQueryChange,
            enabled = enabled,
            readOnly = !active,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = LibraryText),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.primary),
            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                .focusRequester(focusRequester)
                .onFocusChanged { if (it.isFocused && !active && enabled) onActivate() },
            decorationBox = { inner ->
                Box(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (query.isEmpty()) Text(
                        "Search documents",
                        color = LibraryMutedText,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.testTag("library-search-placeholder"),
                    )
                    inner()
                }
            },
        )
        if (active && query.isNotEmpty()) {
            IconButton(onClick = { onQueryChange("") }, modifier = Modifier.size(48.dp)) {
                Icon(
                    painter = painterResource(CoreUiR.drawable.ic_rs_close),
                    contentDescription = "Clear search",
                    tint = LibraryMutedText,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
internal fun LibrarySearchField(onSearch: () -> Unit) = LibrarySearchInput(
    active = false, query = "", onQueryChange = {}, onActivate = onSearch, onClose = {},
)

@Composable
internal fun LibraryHeader(
    title: @Composable () -> Unit,
    selectionMode: Boolean,
    selectedCount: Int,
    onClearSelection: () -> Unit,
    viewMode: LibraryViewMode,
    onNewFolder: () -> Unit,
    onImport: () -> Unit,
    onSignatures: () -> Unit,
    onToggleView: () -> Unit,
    searchActive: Boolean,
    query: String,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    onCloseSearch: () -> Unit,
) {
    Column(Modifier.statusBarsPadding()) {
        AnimatedVisibility(
            visible = !searchActive,
            enter = expandVertically(tween(220)) + fadeIn(tween(180)),
            exit = shrinkVertically(tween(220)) + fadeOut(tween(100)),
        ) {
            AnimatedContent(
                targetState = selectionMode,
                transitionSpec = {
                    (fadeIn(tween(200)) + slideInVertically(tween(220)) { -it / 4 }) togetherWith
                        (fadeOut(tween(150)) + slideOutVertically(tween(180)) { -it / 4 })
                },
                label = "libraryHeaderSelectionTransition",
            ) { inSelection ->
                if (inSelection) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = onClearSelection, modifier = Modifier.size(48.dp)) {
                            Icon(
                                painter = painterResource(CoreUiR.drawable.ic_rs_close),
                                contentDescription = "Cancel selection",
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        Text("$selectedCount selected", style = MaterialTheme.typography.titleLarge, maxLines = 1)
                    }
                } else {
                    LibraryToolbar(title, viewMode, onNewFolder, onImport, onSignatures, onToggleView, applyStatusBarInsets = false)
                }
            }
        }
        LibrarySearchInput(searchActive, query, onQueryChange, onSearch, onCloseSearch, enabled = !selectionMode)
    }
}

internal fun LibrarySort.label(): String = when (this) {
    LibrarySort.NAME -> "Name"
    LibrarySort.CREATED -> "Created"
    LibrarySort.MODIFIED -> "Modified"
    LibrarySort.SIZE -> "Size"
    LibrarySort.PAGE_COUNT -> "Page count"
}

@Composable
internal fun LibrarySortControl(
    sort: LibrarySort,
    direction: LibrarySortDirection,
    onSort: (LibrarySort) -> Unit,
    onDirection: (LibrarySortDirection) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    var anchorBounds by remember { mutableStateOf(Rect.Zero) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(modifier = Modifier.onGloballyPositioned { anchorBounds = it.boundsInRoot() }) {
            Row(
                Modifier.height(34.dp).clip(RoundedCornerShape(8.dp))
                    .clickable(role = Role.Button) { expanded = true }
                    .semantics { contentDescription = "Sort by ${sort.label()}" }
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(painter = painterResource(CoreUiR.drawable.ic_rs_sort_by), contentDescription = null, modifier = Modifier.size(20.dp))
                Text(sort.label(), fontSize = 12.sp, maxLines = 1)
            }
            FrostedDropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                anchorBoundsInRoot = anchorBounds,
                items = LibrarySort.entries.map { field ->
                    FrostedMenuItem(
                        label = field.label(),
                        selected = sort == field,
                        onClick = { onSort(field) },
                    )
                },
            )
        }
        VerticalDivider(Modifier.height(20.dp), color = LibraryOutline)
        RsTooltipIconButton(
            tooltip = if (direction == LibrarySortDirection.ASCENDING) "Sort ascending" else "Sort descending",
            size = 34.dp,
            onClick = {
                onDirection(if (direction == LibrarySortDirection.ASCENDING) LibrarySortDirection.DESCENDING else LibrarySortDirection.ASCENDING)
            },
        ) {
            Icon(
                painter = painterResource(
                    if (direction == LibrarySortDirection.ASCENDING) CoreUiR.drawable.ic_rs_sort_asc else CoreUiR.drawable.ic_rs_sort_desc,
                ),
                contentDescription = null,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibraryDestinationHeader(title: String, subtitle: String? = null, actions: @Composable RowScope.() -> Unit = {}) {
    Column {
        TopAppBar(
            title = { Text(title, fontSize = 24.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = LibraryCanvas),
            actions = actions,
        )
        subtitle?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = LibraryMutedText,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp))
        }
    }
}

/**
 * Breadcrumb path strip (`Home > Parent > Current`).
 * [onSelectSegment] receives `-1` for the root/Home icon, or `0..segments.lastIndex`.
 */
@Composable
internal fun RsBreadcrumbBar(
    segments: List<String>,
    onSelectSegment: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    androidx.compose.material3.Surface(
        shape = RoundedCornerShape(16.dp),
        color = Color(0xFF1C1C1E),
        modifier = modifier.fillMaxWidth().heightIn(min = 36.dp),
    ) {
        Row(
            modifier = Modifier
                .horizontalScroll(androidx.compose.foundation.rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = painterResource(CoreUiR.drawable.ic_rs_folder),
                contentDescription = "Library root",
                tint = LibraryMutedText,
                modifier = Modifier
                    .size(18.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .clickable { onSelectSegment(-1) },
            )
            segments.forEachIndexed { idx, name ->
                Text(
                    text = " › ",
                    color = LibraryMutedText,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(horizontal = 2.dp),
                )
                val isLast = idx == segments.lastIndex
                Text(
                    text = name,
                    color = if (isLast) RsTokens.PrimaryBlueHigh else LibraryMutedText,
                    fontWeight = if (isLast) FontWeight.Medium else FontWeight.Normal,
                    fontSize = 13.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onSelectSegment(idx) }
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                )
            }
        }
    }
}

/**
 * Sleek bottom floating completion pill (`"Move completed."` / `"Copy completed."` + white
 * `"Show in folder"` / `"Show in document"` action button), auto-dismissing after 4500ms.
 */
@Composable
internal fun RsCompletionPill(
    message: String,
    actionLabel: String,
    onAction: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var pillVisible by remember { mutableStateOf(false) }
    var contentVisible by remember { mutableStateOf(false) }

    LaunchedEffect(message, actionLabel) {
        pillVisible = true
        kotlinx.coroutines.delay(110)
        contentVisible = true
        kotlinx.coroutines.delay(4390)
        pillVisible = false
        kotlinx.coroutines.delay(190)
        onDismiss()
    }

    AnimatedVisibility(
        visible = pillVisible,
        enter = slideInVertically(tween(220, easing = RsSineInOut80)) { it / 2 } +
            scaleIn(initialScale = 0.92f, animationSpec = tween(220, easing = RsSineInOut80)) +
            fadeIn(tween(220, easing = RsSineInOut80)),
        exit = fadeOut(tween(180)) + scaleOut(targetScale = 0.94f, animationSpec = tween(180)),
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp),
    ) {
        androidx.compose.material3.Surface(
            shape = RoundedCornerShape(28.dp),
            color = Color(0xFF252528),
            border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
            shadowElevation = 8.dp,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) {
            AnimatedVisibility(
                visible = contentVisible,
                enter = fadeIn(tween(200)) + scaleIn(initialScale = 0.94f, animationSpec = tween(220, easing = RsSineInOut80)),
                exit = fadeOut(tween(150)),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 18.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = message,
                        color = Color.White,
                        fontSize = 14.sp,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(12.dp))
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Color.White)
                            .clickable {
                                onDismiss()
                                onAction()
                            }
                            .padding(horizontal = 14.dp, vertical = 7.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = actionLabel,
                            color = Color(0xFF010102),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}
