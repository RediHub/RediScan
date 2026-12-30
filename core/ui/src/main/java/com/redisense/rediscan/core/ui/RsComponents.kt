package com.redisense.rediscan.core.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.DeviceFontFamilyName
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * Dark-mode color and geometry tokens for RediScan's UI components.
 */
object RsTokens {
    val OledBlack = Color(0xFF010102)
    val CardSurface = Color(0xFF171717)
    val SurfaceElevated = Color(0xFF282828)
    val DialogSurface = Color(0xFF252528)
    val DialogHairline = Color(0x1AFFFFFF)
    val Divider = Color(0xFF3A3A3D)
    val TextPrimary = Color(0xFFFCFCFF)
    val TextSecondary = Color(0xFFA3A3A7)
    val PrimaryBlue = Color(0xFF387AFF)
    val PrimaryBlueHigh = Color(0xFF598FFF)
    val PrimaryContainer = Color(0xFF1C2C4E)
    val OnPrimaryContainer = Color(0xFFD6E4FF)
    val ErrorRed = Color(0xFFFF5E5E)
    val SwitchTrackOff = Color(0xFF636368)

    val CardCornerRadius = 26.dp
    val GridCardCornerRadius = 18.dp
    val DialogCornerRadius = 26.dp
    val ActionBarHeight = 56.dp
    val ExpandedHeaderHeight = 208.dp

    @Suppress("OPT_IN_USAGE")
    val SecFontFamily: FontFamily = FontFamily(
        Font(DeviceFontFamilyName("sec"), FontWeight.Light),
        Font(DeviceFontFamilyName("sec"), FontWeight.Normal),
        Font(DeviceFontFamilyName("sec"), FontWeight.Medium),
        Font(DeviceFontFamilyName("sec"), FontWeight.SemiBold),
        Font(DeviceFontFamilyName("sec"), FontWeight.Bold),
    )
}

/**
 * Collapsing extended app bar + sticky compact action bar + optional sub-header
 * (search / sync status) + scrollable body. Pre-scrolls cleanly without blocking
 * horizontal tab swiping.
 */
@Composable
fun RsCollapsingScaffold(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    expanded: Boolean = true,
    expandedHeight: Dp = RsTokens.ExpandedHeaderHeight,
    compactHeight: Dp = RsTokens.ActionBarHeight,
    navigationIcon: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    compactTitleContent: (@Composable () -> Unit)? = null,
    subHeader: @Composable ColumnScope.() -> Unit = {},
    floatingActionButton: @Composable () -> Unit = {},
    onHeaderScroll: (Float) -> Unit = {},
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val maxCollapsePx = with(density) { (expandedHeight - compactHeight).coerceAtLeast(0.dp).toPx() }
    var collapseOffsetPx by rememberSaveable { mutableFloatStateOf(0f) }
    val effectiveCollapsePx = if (expanded) collapseOffsetPx.coerceIn(0f, maxCollapsePx) else maxCollapsePx
    val collapseFraction = if (maxCollapsePx > 0f) (effectiveCollapsePx / maxCollapsePx).coerceIn(0f, 1f) else 1f
    val currentOnHeaderScroll = androidx.compose.runtime.rememberUpdatedState(onHeaderScroll)

    val nestedScrollConnection = remember(maxCollapsePx, expanded) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (!expanded || maxCollapsePx <= 0f) return Offset.Zero
                val dy = available.y
                if (dy < 0f) {
                    val prev = collapseOffsetPx.coerceIn(0f, maxCollapsePx)
                    val next = (prev - dy).coerceIn(0f, maxCollapsePx)
                    collapseOffsetPx = next
                    val delta = prev - next
                    if (delta != 0f) currentOnHeaderScroll.value(delta)
                    return Offset(0f, delta)
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (!expanded || maxCollapsePx <= 0f) return Offset.Zero
                val dy = available.y
                if (dy > 0f) {
                    val prev = collapseOffsetPx.coerceIn(0f, maxCollapsePx)
                    val next = (prev - dy).coerceIn(0f, maxCollapsePx)
                    collapseOffsetPx = next
                    val delta = prev - next
                    if (delta != 0f) currentOnHeaderScroll.value(delta)
                    return Offset(0f, delta)
                }
                return Offset.Zero
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(RsTokens.OledBlack)
            .nestedScroll(nestedScrollConnection),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Extended title area (collapses from expandedHeight - compactHeight -> 0)
            val extendedAreaDp = with(density) { (maxCollapsePx - effectiveCollapsePx).toDp() }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .background(RsTokens.OledBlack),
            ) {
                if (extendedAreaDp > 1.dp) {
                    val expandedAlpha = (1f - collapseFraction * 1.6f).coerceIn(0f, 1f)
                    val expandedScale = 1f - 0.12f * collapseFraction
                    val parallaxPx = -collapseFraction * with(density) { 18.dp.toPx() }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(extendedAreaDp)
                            .padding(horizontal = 24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Layout(
                            modifier = Modifier.graphicsLayer {
                                alpha = expandedAlpha
                                scaleX = expandedScale
                                scaleY = expandedScale
                                translationY = parallaxPx
                            },
                            content = {
                                Text(
                                    text = title,
                                    fontFamily = RsTokens.SecFontFamily,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 36.sp,
                                    lineHeight = 42.sp,
                                    color = RsTokens.TextPrimary,
                                    textAlign = TextAlign.Center,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (subtitle != null) {
                                    Text(
                                        text = subtitle,
                                        fontFamily = RsTokens.SecFontFamily,
                                        fontSize = 15.sp,
                                        color = RsTokens.TextSecondary,
                                        textAlign = TextAlign.Center,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(top = 4.dp),
                                    )
                                }
                            },
                        ) { measurables, constraints ->
                            val titlePlaceable = measurables[0].measure(constraints)
                            val subtitlePlaceable = measurables.getOrNull(1)?.measure(constraints)
                            // Report only title's height so Alignment.Center keeps all 4 tab titles on the exact same Y.
                            val width = maxOf(titlePlaceable.width, subtitlePlaceable?.width ?: 0)
                            layout(width, titlePlaceable.height) {
                                titlePlaceable.placeRelative((width - titlePlaceable.width) / 2, 0)
                                subtitlePlaceable?.placeRelative(
                                    (width - subtitlePlaceable.width) / 2,
                                    titlePlaceable.height,
                                )
                            }
                        }
                    }
                }

                // Sticky compact action bar (56.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(compactHeight)
                        .padding(start = if (navigationIcon != null) 4.dp else 20.dp, end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    navigationIcon?.invoke()
                    val compactAlpha = ((collapseFraction - 0.45f) / 0.4f).coerceIn(0f, 1f)
                    val compactSlidePx = (1f - compactAlpha) * with(density) { 6.dp.toPx() }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .graphicsLayer {
                                alpha = compactAlpha
                                translationY = compactSlidePx
                            },
                    ) {
                        if (compactTitleContent != null) {
                            compactTitleContent()
                        } else {
                            Text(
                                text = title,
                                fontFamily = RsTokens.SecFontFamily,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 20.sp,
                                color = RsTokens.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        content = actions,
                    )
                }

                subHeader()
            }

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                content()
            }
        }

        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .navigationBarsPadding()
                .padding(16.dp),
        ) {
            floatingActionButton()
        }
    }
}

/** Grouped card container (`#171717`, `26.dp` squircle). */
@Composable
fun RsGroupedCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = RsTokens.CardCornerRadius,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(cornerRadius))
            .background(RsTokens.CardSurface),
        content = content,
    )
}

@Composable
fun RsInsetDivider(
    modifier: Modifier = Modifier,
    startIndent: Dp = 16.dp,
    endIndent: Dp = 16.dp,
) {
    HorizontalDivider(
        modifier = modifier.padding(start = startIndent, end = endIndent),
        thickness = 0.5.dp,
        color = RsTokens.Divider,
    )
}

@Composable
fun RsSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = title,
        fontFamily = RsTokens.SecFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        color = RsTokens.TextSecondary,
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 8.dp),
    )
}

/**
 * Bottom-anchored modal dialog (`26.dp` squircle, `#252528` surface,
 * `1.dp` `#1AFFFFFF` hairline, full-width `Cancel | Confirm` action row).
 */
@Composable
fun RsBottomDialog(
    title: String,
    onDismissRequest: () -> Unit,
    confirmLabel: String,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
    dismissLabel: String = "Cancel",
    confirmEnabled: Boolean = true,
    isDestructive: Boolean = false,
    body: @Composable ColumnScope.() -> Unit = {},
) {
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val density = LocalDensity.current
        val enterProgress = remember { Animatable(0f) }
        val maxSlidePx = with(density) { 36.dp.toPx() }
        LaunchedEffect(Unit) {
            enterProgress.animateTo(1f, tween(220, easing = RsSineInOut80))
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind { drawRect(Color.Black.copy(alpha = 0.55f * enterProgress.value)) }
                .imePadding()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismissRequest,
                ),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Column(
                modifier = modifier
                    .widthIn(max = 480.dp)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 12.dp)
                    .graphicsLayer {
                        val p = enterProgress.value
                        val scale = 0.95f + 0.05f * p
                        alpha = p
                        scaleX = scale
                        scaleY = scale
                        translationY = maxSlidePx * (1f - p)
                    }
                    .clip(RoundedCornerShape(RsTokens.DialogCornerRadius))
                    .background(RsTokens.DialogSurface)
                    .border(1.dp, RsTokens.DialogHairline, RoundedCornerShape(RsTokens.DialogCornerRadius))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
                    .padding(top = 24.dp, bottom = 8.dp),
            ) {
                Text(
                    text = title,
                    fontFamily = RsTokens.SecFontFamily,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 19.sp,
                    color = RsTokens.TextPrimary,
                    modifier = Modifier.padding(horizontal = 24.dp),
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 14.dp),
                    content = body,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                            .clip(RoundedCornerShape(22.dp))
                            .clickable(role = Role.Button, onClick = onDismissRequest),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = dismissLabel,
                            fontFamily = RsTokens.SecFontFamily,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 15.sp,
                            color = RsTokens.TextPrimary,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .width(1.dp)
                            .height(18.dp)
                            .background(RsTokens.Divider),
                    )
                    val confirmColor = when {
                        !confirmEnabled -> RsTokens.TextSecondary.copy(alpha = 0.4f)
                        isDestructive -> RsTokens.ErrorRed
                        else -> RsTokens.PrimaryBlueHigh
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                            .clip(RoundedCornerShape(22.dp))
                            .clickable(enabled = confirmEnabled, role = Role.Button, onClick = onConfirm),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = confirmLabel,
                            fontFamily = RsTokens.SecFontFamily,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 15.sp,
                            color = confirmColor,
                        )
                    }
                }
            }
        }
    }
}

/** Pill toggle switch. */
@Composable
fun RsSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val trackColor by animateColorAsState(
        targetValue = if (checked) RsTokens.PrimaryBlue else RsTokens.SwitchTrackOff,
        animationSpec = tween(180),
        label = "rsSwitchTrack",
    )
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 21.dp else 3.dp,
        animationSpec = tween(180),
        label = "rsSwitchThumb",
    )
    Box(
        modifier = modifier
            .width(44.dp)
            .height(26.dp)
            .clip(CircleShape)
            .background(trackColor.copy(alpha = if (enabled) 1f else 0.45f))
            .clickable(enabled = enabled, role = Role.Switch) { onCheckedChange(!checked) },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .offset(x = thumbOffset)
                .size(20.dp)
                .clip(CircleShape)
                .background(Color.White),
        )
    }
}

/** Subtle 0.97f press-scale micro-animation on 120fps [graphicsLayer]. */
@Composable
fun Modifier.rsPressScale(
    interactionSource: MutableInteractionSource,
    pressedScale: Float = 0.97f,
): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = tween(120, easing = RsSineInOut80),
        label = "rsPressScale",
    )
    return this.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/**
 * Floating long-press tooltip pill anchored below (or above if near the bottom
 * edge) the wrapped control, auto-dismissing after 1600 ms or on tap/outside touch.
 */
@Composable
fun RsTooltipPopup(
    label: String,
    visible: Boolean,
    onDismiss: () -> Unit,
) {
    if (!visible || label.isBlank()) return
    LaunchedEffect(visible, label) {
        delay(1600L)
        onDismiss()
    }
    val density = LocalDensity.current
    val gapPx = with(density) { 8.dp.roundToPx() }
    val marginPx = with(density) { 12.dp.roundToPx() }
    val positionProvider = remember(gapPx, marginPx) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
            ): IntOffset {
                val centeredX = anchorBounds.left + (anchorBounds.width - popupContentSize.width) / 2
                val maxX = (windowSize.width - popupContentSize.width - marginPx).coerceAtLeast(marginPx)
                val x = centeredX.coerceIn(marginPx, maxX)
                val belowY = anchorBounds.bottom + gapPx
                val aboveY = anchorBounds.top - popupContentSize.height - gapPx
                val y = if (belowY + popupContentSize.height <= windowSize.height - marginPx || aboveY < marginPx) {
                    belowY.coerceAtMost((windowSize.height - popupContentSize.height - marginPx).coerceAtLeast(marginPx))
                } else {
                    aboveY
                }
                return IntOffset(x, y)
            }
        }
    }
    var animateIn by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { animateIn = true }
    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = false, dismissOnBackPress = true, dismissOnClickOutside = true),
    ) {
        AnimatedVisibility(
            visible = animateIn,
            enter = fadeIn(tween(150)) + scaleIn(tween(160, easing = RsSineInOut80), initialScale = 0.92f),
            exit = fadeOut(tween(120)) + scaleOut(tween(120), targetScale = 0.92f),
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(Color(0xFF36363A).copy(alpha = 0.94f))
                    .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(50))
                    .clickable(onClick = onDismiss)
                    .padding(horizontal = 16.dp, vertical = 9.dp),
            ) {
                Text(
                    text = label,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    fontFamily = RsTokens.SecFontFamily,
                    color = RsTokens.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Drop-in replacement for unlabeled `IconButton`s that shows a floating tooltip
 * pill on long-press (with haptic feedback).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RsTooltipIconButton(
    tooltip: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    size: Dp = 48.dp,
    content: @Composable () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    var showTooltip by remember { mutableStateOf(false) }
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .semantics { contentDescription = tooltip }
            .combinedClickable(
                enabled = enabled,
                role = Role.Button,
                onClick = {
                    showTooltip = false
                    onClick()
                },
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    showTooltip = true
                },
            )
            .alpha(if (enabled) 1f else 0.38f),
        contentAlignment = Alignment.Center,
    ) {
        content()
        RsTooltipPopup(
            label = tooltip,
            visible = showTooltip,
            onDismiss = { showTooltip = false },
        )
    }
}

/**
 * Hosts a [RsTooltipPopup] alongside custom clickable controls (e.g. FABs or pill toggles)
 * by passing `onLongClick` to the child's `combinedClickable`.
 */
@Composable
fun RsTooltipBox(
    tooltip: String,
    modifier: Modifier = Modifier,
    content: @Composable (onLongClick: () -> Unit) -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    var showTooltip by remember { mutableStateOf(false) }
    Box(modifier = modifier) {
        content {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            showTooltip = true
        }
        RsTooltipPopup(
            label = tooltip,
            visible = showTooltip,
            onDismiss = { showTooltip = false },
        )
    }
}
