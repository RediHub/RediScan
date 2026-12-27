package com.redisense.rediscan.core.ui

import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Constraints
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RippleConfiguration
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * Frosted-glass color tokens. Accents always come from
 * [MaterialTheme.colorScheme.primary] so Material You dynamic color is preserved.
 */
object FrostedTokens {
    val DarkBackground = Color(0xFF141518)
    val LightBackground = Color(0xFFF6F6F6)
    val DarkDropdownBg = Color(0xFF2D2D30)
    val LightDropdownBg = Color(0xFFFCFCFF)
    val DarkDropdownStroke = Color(0x1AFFFFFF)
    val LightDropdownStroke = Color(0xB2FFFFFF)
    val DarkToastBg = Color(0xB8232323)
    val LightToastBg = Color(0xB84D4D4D)
    val DarkTextPrimary = Color(0xFFFCFCFF)
    val LightTextPrimary = Color(0xFF010102)
    val DarkTextSecondary = Color(0xFFA3A3A7)
    val LightTextSecondary = Color(0xFF848487)

    val DropdownShape: Shape = RoundedCornerShape(26.dp)
    val ToastShape: Shape = RoundedCornerShape(22.dp)
    val BlurRadius: Dp = 26.dp
    const val FrostAlphaApi31: Float = 0.48f
    const val FrostAlphaFallback: Float = 0.92f
}

val RsEaseOut = CubicBezierEasing(0.17f, 0.17f, 0.25f, 1.0f)
val RsSineInOut80 = CubicBezierEasing(0.33f, 0.0f, 0.20f, 1.0f)
val RsSineInOut90 = CubicBezierEasing(0.33f, 0.0f, 0.10f, 1.0f)

/**
 * Extra bottom padding that scrollable destinations should add when the floating
 * bottom navigation pill overlays the screen, so the last item scrolls clear of it.
 */
val LocalFloatingBarBottomPadding = compositionLocalOf { 0.dp }

/**
 * Circular selection indicator — subtle outlined circle when unselected,
 * spring-animated Material You accent circle with crisp checkmark when selected.
 */
@Composable
fun RsSelectionCircle(
    selected: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = 22.dp,
    unselectedBg: Color = Color.Transparent,
    unselectedStroke: Color = Color.White.copy(alpha = 0.45f),
) {
    val accent = MaterialTheme.colorScheme.primary
    val bg by animateColorAsState(
        targetValue = if (selected) accent else unselectedBg,
        animationSpec = tween(160, easing = RsSineInOut80),
        label = "selectionCircleBg",
    )
    val stroke by animateColorAsState(
        targetValue = if (selected) accent else unselectedStroke,
        animationSpec = tween(160, easing = RsSineInOut80),
        label = "selectionCircleStroke",
    )
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(bg)
            .border(1.5.dp, stroke, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        AnimatedVisibility(
            visible = selected,
            enter = scaleIn(spring(dampingRatio = 0.65f, stiffness = 500f)) + fadeIn(tween(120)),
            exit = scaleOut(tween(110)) + fadeOut(tween(100)),
        ) {
            Icon(
                imageVector = Icons.Filled.Check,
                contentDescription = "Selected",
                tint = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.size(size * 0.64f),
            )
        }
    }
}

/**
 * Floating frosted-glass pill bar used for bottom navigation and selection
 * action bars.
 */
@Composable
fun FrostedFloatingPillBar(
    backdropLayer: GraphicsLayer?,
    offsetFromLayer: Offset,
    modifier: Modifier = Modifier,
    shape: Shape = CircleShape,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier
            .shadow(
                elevation = 16.dp,
                shape = shape,
                ambientColor = Color.Black.copy(alpha = 0.55f),
                spotColor = Color.Black.copy(alpha = 0.55f),
            ),
    ) {
        FrostedGlassSurface(
            backdropLayer = backdropLayer,
            offsetFromLayer = offsetFromLayer,
            shape = shape,
            blurRadius = 26.dp,
            darkTheme = true,
            tintColor = Color(0xFF232428),
            tintAlphaOverride = 0.46f,
            strokeColor = Color(0x2EFFFFFF),
            backdropFillColor = FrostedTokens.DarkBackground,
            content = content,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun rsRippleConfiguration(isDark: Boolean = true): RippleConfiguration = RippleConfiguration(
    color = if (isDark) Color.White else Color.Black,
    rippleAlpha = RippleAlpha(
        draggedAlpha = if (isDark) 0.16f else 0.08f,
        focusedAlpha = if (isDark) 0.16f else 0.08f,
        hoveredAlpha = if (isDark) 0.12f else 0.06f,
        pressedAlpha = if (isDark) 0.20f else 0.10f,
    ),
)

internal class FrostedOverlayEntry(
    val id: Int,
    val onDismiss: () -> Unit,
    val content: @Composable BoxScope.(backdropLayer: GraphicsLayer, rootOrigin: Offset, rootSize: IntSize) -> Unit,
)

/**
 * App-root coordinator that renders frosted-glass overlays inside the same root [Box]
 * as screen content so [BlurEffect] can sample the live [GraphicsLayer] behind them.
 */
@Stable
class FrostedOverlayController {
    private var nextId = 1
    internal val overlays = mutableStateListOf<FrostedOverlayEntry>()
    internal var toastMessage by mutableStateOf<String?>(null)
    internal var toastVisible by mutableStateOf(false)
    private var toastSeq by mutableIntStateOf(0)

    val isOverlayVisible: Boolean
        get() = overlays.isNotEmpty() || toastVisible

    fun showToast(message: String) {
        toastMessage = message
        toastVisible = true
        toastSeq += 1
    }

    internal fun currentToastSeq(): Int = toastSeq

    internal fun dismissToast() {
        toastVisible = false
    }

    internal fun upsert(
        id: Int?,
        onDismiss: () -> Unit,
        content: @Composable BoxScope.(GraphicsLayer, Offset, IntSize) -> Unit,
    ): Int {
        val resolvedId = id ?: nextId++
        val entry = FrostedOverlayEntry(resolvedId, onDismiss, content)
        val existingIdx = overlays.indexOfFirst { it.id == resolvedId }
        if (existingIdx >= 0) {
            overlays[existingIdx] = entry
        } else {
            overlays.add(entry)
        }
        return resolvedId
    }

    internal fun remove(id: Int) {
        overlays.removeAll { it.id == id }
    }
}

val LocalFrostedOverlayController = compositionLocalOf<FrostedOverlayController?> { null }

/**
 * Wraps the entire app root so any screen can open real-time frosted-glass dropdowns,
 * popovers, and toast pills without separate popup windows.
 */
@Composable
fun FrostedBackdropHost(
    modifier: Modifier = Modifier,
    darkTheme: Boolean = true,
    content: @Composable () -> Unit,
) {
    val controller = remember { FrostedOverlayController() }
    val backdropLayer = rememberGraphicsLayer()
    var rootOrigin by remember { mutableStateOf(Offset.Zero) }
    var rootSize by remember { mutableStateOf(IntSize.Zero) }

    LaunchedEffect(controller.currentToastSeq()) {
        if (controller.toastVisible) {
            delay(2200)
            controller.dismissToast()
        }
    }

    CompositionLocalProvider(LocalFrostedOverlayController provides controller) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .onGloballyPositioned { coords ->
                    rootOrigin = coords.positionInRoot()
                    rootSize = coords.size
                },
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithContent {
                        if (controller.isOverlayVisible) {
                            backdropLayer.record {
                                this@drawWithContent.drawContent()
                            }
                            drawLayer(backdropLayer)
                        } else {
                            drawContent()
                        }
                    },
            ) {
                content()
            }

            if (controller.overlays.isNotEmpty()) {
                val topOverlay = controller.overlays.last()
                BackHandler { topOverlay.onDismiss() }

                // Transparent full-screen scrim behind the frosted surfaces.
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { topOverlay.onDismiss() },
                        ),
                )

                for (entry in controller.overlays) {
                    entry.content(this, backdropLayer, rootOrigin, rootSize)
                }
            }

            FrostedToastOverlay(
                message = controller.toastMessage,
                visible = controller.toastVisible,
                backdropLayer = backdropLayer,
                rootOrigin = rootOrigin,
                rootSize = rootSize,
                darkTheme = darkTheme,
            )
        }
    }
}

data class FrostedMenuItem(
    val label: String,
    val selected: Boolean = false,
    val enabled: Boolean = true,
    val isDestructive: Boolean = false,
    val onClick: () -> Unit,
)

/**
 * Frosted-glass dropdown menu rendered inside [FrostedBackdropHost]'s root [Box].
 * Automatically flips above [anchorBoundsInRoot] when near the bottom of the screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FrostedDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    anchorBoundsInRoot: Rect,
    items: List<FrostedMenuItem>,
    darkTheme: Boolean = true,
) {
    val controller = LocalFrostedOverlayController.current
    var entryId by remember { mutableStateOf<Int?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            entryId?.let { controller?.remove(it) }
        }
    }

    if (controller == null) return

    if (expanded) {
        entryId = controller.upsert(entryId, onDismissRequest) { backdropLayer, rootOrigin, rootSize ->
            FrostedDropdownCard(
                anchorBoundsInRoot = anchorBoundsInRoot,
                backdropLayer = backdropLayer,
                rootOrigin = rootOrigin,
                rootSize = rootSize,
                items = items,
                onDismissRequest = onDismissRequest,
                darkTheme = darkTheme,
            )
        }
    } else if (entryId != null) {
        controller.remove(entryId!!)
        entryId = null
    }
}

/**
 * Generic frosted-glass anchored panel (e.g. Settings info popover) rendered inside [FrostedBackdropHost].
 */
@Composable
fun FrostedAnchoredPanel(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    anchorBoundsInRoot: Rect,
    maxWidth: Dp = 320.dp,
    maxHeight: Dp = 420.dp,
    darkTheme: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val controller = LocalFrostedOverlayController.current
    var entryId by remember { mutableStateOf<Int?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            entryId?.let { controller?.remove(it) }
        }
    }

    if (controller == null) return

    if (expanded) {
        entryId = controller.upsert(entryId, onDismissRequest) { backdropLayer, rootOrigin, rootSize ->
            FrostedPanelCard(
                anchorBoundsInRoot = anchorBoundsInRoot,
                backdropLayer = backdropLayer,
                rootOrigin = rootOrigin,
                rootSize = rootSize,
                maxWidth = maxWidth,
                maxHeight = maxHeight,
                darkTheme = darkTheme,
                content = content,
            )
        }
    } else if (entryId != null) {
        controller.remove(entryId!!)
        entryId = null
    }
}

/**
 * Reusable 3-layer frosted glass container (live [BlurEffect] + 72% tint + crisp content).
 * Used by both root-hosted overlays and local frosted panels (camera overlays, page footers).
 */
@Composable
fun FrostedGlassSurface(
    backdropLayer: GraphicsLayer?,
    offsetFromLayer: Offset,
    shape: Shape = FrostedTokens.DropdownShape,
    blurRadius: Dp = FrostedTokens.BlurRadius,
    darkTheme: Boolean = true,
    tintColor: Color = if (darkTheme) FrostedTokens.DarkDropdownBg else FrostedTokens.LightDropdownBg,
    tintAlphaOverride: Float? = null,
    strokeColor: Color = if (darkTheme) FrostedTokens.DarkDropdownStroke else FrostedTokens.LightDropdownStroke,
    backdropFillColor: Color = if (darkTheme) FrostedTokens.DarkBackground else FrostedTokens.LightBackground,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val density = LocalDensity.current
    val supportsApi33Frost = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && backdropLayer != null
    val supportsBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && backdropLayer != null
    val blurPx = with(density) { blurRadius.toPx() }
    val blurPadPx = kotlin.math.ceil(blurPx).toInt().coerceAtLeast(0)
    val overscanLayout = Modifier
        .layout { measurable, constraints ->
            val pad = if (constraints.hasBoundedWidth && constraints.hasBoundedHeight) blurPadPx else 0
            val placeable = measurable.measure(
                if (pad > 0) {
                    Constraints.fixed(
                        constraints.maxWidth + pad * 2,
                        constraints.maxHeight + pad * 2,
                    )
                } else {
                    constraints
                },
            )
            layout(
                if (constraints.hasBoundedWidth) constraints.maxWidth else placeable.width,
                if (constraints.hasBoundedHeight) constraints.maxHeight else placeable.height,
            ) {
                placeable.place(-pad, -pad)
            }
        }
        .clipToBounds()
    val tintAlpha = if (supportsBlur) (tintAlphaOverride ?: FrostedTokens.FrostAlphaApi31) else FrostedTokens.FrostAlphaFallback
    val borderBrush = remember(darkTheme, strokeColor) {
        if (darkTheme) {
            Brush.linearGradient(
                colors = listOf(
                    Color.White.copy(alpha = 0.22f),
                    strokeColor,
                    Color.White.copy(alpha = 0.06f),
                ),
            )
        } else {
            Brush.linearGradient(
                colors = listOf(
                    Color.White.copy(alpha = 0.85f),
                    strokeColor,
                    Color.White.copy(alpha = 0.35f),
                ),
            )
        }
    }

    Box(
        modifier = modifier
            .clip(shape)
            .then(
                if (strokeColor != Color.Transparent) {
                    Modifier.border(1.dp, borderBrush, shape)
                } else {
                    Modifier
                },
            ),
    ) {
        if (supportsApi33Frost) {
            val shader = remember { RuntimeShader(FROST_SURFACE_AGSL) }
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .then(overscanLayout)
                    .graphicsLayer {
                        shader.setFloatUniform("tintRgb", tintColor.red, tintColor.green, tintColor.blue)
                        shader.setFloatUniform("tintAlpha", tintAlpha)
                        shader.setFloatUniform("curveScale", if (darkTheme) 0.80f else 0.88f)
                        shader.setFloatUniform("curveBias", if (darkTheme) 0.054f else 0.10f)
                        val blurEffect = AndroidRenderEffect.createBlurEffect(
                            blurPx,
                            blurPx,
                            Shader.TileMode.CLAMP,
                        )
                        val shaderEffect = AndroidRenderEffect.createRuntimeShaderEffect(
                            shader,
                            "content",
                        )
                        renderEffect = AndroidRenderEffect.createChainEffect(
                            shaderEffect,
                            blurEffect,
                        ).asComposeRenderEffect()
                    }
                    .drawBehind {
                        clipRect {
                            drawRect(backdropFillColor)
                            translate(
                                left = -(offsetFromLayer.x - blurPadPx.toFloat()),
                                top = -(offsetFromLayer.y - blurPadPx.toFloat()),
                            ) {
                                drawLayer(backdropLayer!!)
                            }
                        }
                    },
            )
        } else {
            if (supportsBlur) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .then(overscanLayout)
                        .graphicsLayer {
                            renderEffect = BlurEffect(blurPx, blurPx, TileMode.Clamp)
                        }
                        .drawBehind {
                            clipRect {
                                drawRect(backdropFillColor)
                                translate(
                                    left = -(offsetFromLayer.x - blurPadPx.toFloat()),
                                    top = -(offsetFromLayer.y - blurPadPx.toFloat()),
                                ) {
                                    drawLayer(backdropLayer!!)
                                }
                            }
                        },
                )
            }
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(tintColor.copy(alpha = tintAlpha)),
            )
        }
        content()
    }
}

private const val FROST_SURFACE_AGSL = """
uniform shader content;
uniform float3 tintRgb;
uniform float tintAlpha;
uniform float curveScale;
uniform float curveBias;

half4 main(float2 fragCoord) {
    float3 base = content.eval(fragCoord).rgb;
    float lum = dot(base, float3(0.299, 0.587, 0.114));
    float3 sat = mix(float3(lum), base, 1.28);
    float3 curved = clamp(sat * curveScale + float3(curveBias), 0.0, 1.0);
    float3 col = mix(curved, tintRgb, tintAlpha);
    return half4(clamp(col, 0.0, 1.0), 1.0);
}
"""

private const val LIQUID_GLASS_BLUE_FAB_AGSL = """
uniform shader content;
uniform float2 resolution;
uniform float padPx;
uniform float cornerRadius;
uniform float scrollOffsetPx;
uniform float scrollEnergy;

float sdRoundedRect(float2 p, float2 b, float r) {
    float2 q = abs(p) - b + float2(r);
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
}

float passingRim(float2 localCoord, float2 n, float2 res, float phase) {
    float env = sin(phase * 3.14159265);
    float lightY = mix(res.y * 1.45, -res.y * 0.45, phase);
    float2 dVec = float2(-0.15 * res.x, lightY) - localCoord;
    float2 dDir = dVec / max(length(dVec), 1.0);
    return pow(max(dot(n, dDir), 0.0), 1.15) * exp(-dot(dVec, dVec) / max(res.y * res.y * 1.25, 1.0)) * env;
}

half4 main(float2 fragCoord) {
    float2 localCoord = fragCoord - float2(padPx);
    float2 halfSize = resolution * 0.5;
    float2 p = localCoord - halfSize;
    float r = min(cornerRadius, min(halfSize.x, halfSize.y));
    float d = sdRoundedRect(p, halfSize, r);

    float2 q = abs(p) - halfSize + float2(r);
    float2 s = float2(p.x >= 0.0 ? 1.0 : -1.0, p.y >= 0.0 ? 1.0 : -1.0);
    float2 n;
    if (q.x > 0.0 || q.y > 0.0) {
        n = normalize(max(q, 0.0)) * s;
    } else if (q.x > q.y) {
        n = float2(s.x, 0.0);
    } else {
        n = float2(0.0, s.y);
    }

    float edgeBand = exp(-max(-d, 0.0) / max(resolution.x * 0.18, 1.0));
    float2 disp = -n * pow(edgeBand, 1.4) * (resolution.x * 0.025);
    float2 pSample = clamp(fragCoord + disp, float2(0.0), resolution + float2(padPx * 2.0));
    float3 base = content.eval(pSample).rgb;

    float lum = dot(base, float3(0.299, 0.587, 0.114));
    float3 sat = mix(float3(lum), base, 1.28);
    float3 curved = clamp(sat * 0.80 + float3(0.054), 0.0, 1.0);

    float tintAlpha = 0.42 + 0.08 * edgeBand;
    float3 col = mix(curved, float3(0.180, 0.435, 0.945), tintAlpha);

    float thumbLight = smoothstep(0.18, 0.78, lum);
    float pitch = max(resolution.y * 3.4, 1.0);
    float p0 = fract(scrollOffsetPx / pitch);
    float p1 = fract(scrollOffsetPx / pitch + 0.5);
    float scrollMod = clamp(scrollEnergy, 0.0, 1.0) * (0.70 + 0.50 * thumbLight);
    float rimGlow = (passingRim(localCoord, n, resolution, p0) + passingRim(localCoord, n, resolution, p1)) * scrollMod;

    float bevelDist = d + resolution.x * 0.04;
    float innerBevel = exp(-(bevelDist * bevelDist) / max(resolution.x * resolution.x * 0.011, 1.0));
    col += innerBevel * rimGlow * float3(0.82, 0.91, 1.0) * 0.34;

    float rimWidth = max(resolution.x * 0.017, 1.1);
    float rim = smoothstep(rimWidth * 1.35, 0.0, abs(d + rimWidth * 0.5));
    float topLeft = clamp(dot(n, normalize(float2(-0.55, -0.83))) * 0.5 + 0.5, 0.0, 1.0);
    float3 hairlineCol = mix(float3(0.28, 0.50, 0.92), float3(0.68, 0.81, 1.0), topLeft * 0.45) + clamp(rimGlow, 0.0, 1.0) * float3(0.32, 0.38, 0.46);
    col = mix(col, clamp(hairlineCol, 0.0, 1.0), rim * (0.38 + 0.26 * topLeft));

    return half4(clamp(col, 0.0, 1.0), 1.0);
}
"""

@Composable
fun LiquidGlassBlueFabSurface(
    backdropLayer: GraphicsLayer?,
    offsetFromLayer: Offset,
    shape: Shape = RoundedCornerShape(18.dp),
    cornerRadius: Dp = 18.dp,
    scrollOffsetPx: Float = 0f,
    scrollEnergy: Float = 0f,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && backdropLayer != null) {
        val density = LocalDensity.current
        val blurPx = with(density) { 26.dp.toPx() }
        val blurPadPx = kotlin.math.ceil(blurPx).toInt().coerceAtLeast(0)
        val cornerRadiusPx = with(density) { cornerRadius.toPx() }
        var sizePx by remember { mutableStateOf(IntSize.Zero) }

        val shader = remember { RuntimeShader(LIQUID_GLASS_BLUE_FAB_AGSL) }
        val blurEffect = remember(blurPx) {
            AndroidRenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP)
        }

        Box(
            modifier = modifier
                .clip(shape)
                .onSizeChanged { sizePx = it },
        ) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .layout { measurable, constraints ->
                        val pad = if (constraints.hasBoundedWidth && constraints.hasBoundedHeight) blurPadPx else 0
                        val placeable = measurable.measure(
                            if (pad > 0) {
                                Constraints.fixed(
                                    constraints.maxWidth + pad * 2,
                                    constraints.maxHeight + pad * 2,
                                )
                            } else {
                                constraints
                            },
                        )
                        layout(
                            if (constraints.hasBoundedWidth) constraints.maxWidth else placeable.width,
                            if (constraints.hasBoundedHeight) constraints.maxHeight else placeable.height,
                        ) {
                            placeable.place(-pad, -pad)
                        }
                    }
                    .clipToBounds()
                    .graphicsLayer {
                        if (sizePx.width > 0 && sizePx.height > 0) {
                            shader.setFloatUniform("resolution", sizePx.width.toFloat(), sizePx.height.toFloat())
                            shader.setFloatUniform("padPx", blurPadPx.toFloat())
                            shader.setFloatUniform("cornerRadius", cornerRadiusPx)
                            shader.setFloatUniform("scrollOffsetPx", scrollOffsetPx)
                            shader.setFloatUniform("scrollEnergy", scrollEnergy)
                            val shaderEffect = AndroidRenderEffect.createRuntimeShaderEffect(shader, "content")
                            renderEffect = AndroidRenderEffect.createChainEffect(shaderEffect, blurEffect)
                                .asComposeRenderEffect()
                        }
                    }
                    .drawBehind {
                        clipRect {
                            drawRect(FrostedTokens.DarkBackground)
                            translate(
                                left = -(offsetFromLayer.x - blurPadPx.toFloat()),
                                top = -(offsetFromLayer.y - blurPadPx.toFloat()),
                            ) {
                                drawLayer(backdropLayer)
                            }
                        }
                    },
            )
            content()
        }
    } else {
        FrostedGlassSurface(
            backdropLayer = backdropLayer,
            offsetFromLayer = offsetFromLayer,
            shape = shape,
            blurRadius = 12.dp,
            tintColor = RsTokens.PrimaryBlue,
            tintAlphaOverride = 0.34f,
            strokeColor = Color(0xFF488AFF),
            modifier = modifier,
            content = content,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FrostedDropdownCard(
    anchorBoundsInRoot: Rect,
    backdropLayer: GraphicsLayer,
    rootOrigin: Offset,
    rootSize: IntSize,
    items: List<FrostedMenuItem>,
    onDismissRequest: () -> Unit,
    darkTheme: Boolean,
) {
    val density = LocalDensity.current
    var cardSize by remember { mutableStateOf(IntSize.Zero) }
    var appeared by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { appeared = true }

    val animProgress by animateFloatAsState(
        targetValue = if (appeared) 1f else 0f,
        animationSpec = tween(durationMillis = 180, easing = RsEaseOut),
        label = "frostedDropdownEnter",
    )

    val marginPx = with(density) { 10.dp.toPx() }
    val gapPx = with(density) { 4.dp.toPx() }
    val maxW = with(density) { ((rootSize.width / density.density) - 24f).coerceIn(108f, 280f).dp }
    val maxH = with(density) { ((rootSize.height / density.density) * 0.48f).coerceIn(160f, 420f).dp }

    val relAnchorLeft = anchorBoundsInRoot.left - rootOrigin.x
    val relAnchorRight = anchorBoundsInRoot.right - rootOrigin.x
    val relAnchorTop = anchorBoundsInRoot.top - rootOrigin.y
    val relAnchorBottom = anchorBoundsInRoot.bottom - rootOrigin.y

    val cardW = cardSize.width.toFloat()
    val cardH = cardSize.height.toFloat()

    val preferredX = if (relAnchorLeft + cardW > rootSize.width - marginPx) {
        relAnchorRight - cardW
    } else {
        relAnchorLeft
    }
    val dropdownX = preferredX.coerceIn(marginPx, (rootSize.width - cardW - marginPx).coerceAtLeast(marginPx))

    val openAbove = cardH > 0f && (relAnchorBottom + gapPx + cardH > rootSize.height - marginPx) && (relAnchorTop - gapPx - cardH >= marginPx)
    val rawY = if (openAbove) relAnchorTop - gapPx - cardH else relAnchorBottom + gapPx
    val dropdownY = rawY.coerceIn(marginPx, (rootSize.height - cardH - marginPx).coerceAtLeast(marginPx))

    val textPrimary = if (darkTheme) FrostedTokens.DarkTextPrimary else FrostedTokens.LightTextPrimary
    val accentColor = MaterialTheme.colorScheme.primary
    val errorColor = MaterialTheme.colorScheme.error

    CompositionLocalProvider(LocalRippleConfiguration provides rsRippleConfiguration(darkTheme)) {
        FrostedGlassSurface(
            backdropLayer = backdropLayer,
            offsetFromLayer = Offset(dropdownX, dropdownY),
            shape = FrostedTokens.DropdownShape,
            darkTheme = darkTheme,
            modifier = Modifier
                .offset { IntOffset(dropdownX.roundToInt(), dropdownY.roundToInt()) }
                .onSizeChanged { cardSize = it }
                .graphicsLayer {
                    val scale = 0.92f + 0.08f * animProgress
                    scaleX = scale
                    scaleY = scale
                    alpha = animProgress
                    transformOrigin = TransformOrigin(
                        pivotFractionX = if (relAnchorLeft > rootSize.width * 0.5f) 0.85f else 0.15f,
                        pivotFractionY = if (openAbove) 1f else 0f,
                    )
                }
                .width(IntrinsicSize.Max)
                .widthIn(min = 108.dp, max = maxW)
                .heightIn(max = maxH),
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 8.dp),
            ) {
                items.forEach { item ->
                    val labelColor = when {
                        !item.enabled -> textPrimary.copy(alpha = 0.38f)
                        item.isDestructive -> errorColor
                        item.selected -> accentColor
                        else -> textPrimary
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics {
                                selected = item.selected
                                if (item.selected) stateDescription = "Selected"
                            }
                            .clickable(
                                enabled = item.enabled,
                                interactionSource = remember { MutableInteractionSource() },
                                indication = ripple(bounded = true),
                                role = Role.Button,
                                onClick = {
                                    onDismissRequest()
                                    item.onClick()
                                },
                            )
                            .padding(horizontal = 18.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = item.label,
                            fontSize = 16.5.sp,
                            fontWeight = if (item.selected) FontWeight.Medium else FontWeight.Normal,
                            color = labelColor,
                            modifier = Modifier.weight(1f),
                        )
                        if (item.selected) {
                            Spacer(Modifier.width(12.dp))
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = "Selected",
                                tint = accentColor,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FrostedPanelCard(
    anchorBoundsInRoot: Rect,
    backdropLayer: GraphicsLayer,
    rootOrigin: Offset,
    rootSize: IntSize,
    maxWidth: Dp,
    maxHeight: Dp,
    darkTheme: Boolean,
    content: @Composable ColumnScope.() -> Unit,
) {
    val density = LocalDensity.current
    var cardSize by remember { mutableStateOf(IntSize.Zero) }
    var appeared by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { appeared = true }

    val animProgress by animateFloatAsState(
        targetValue = if (appeared) 1f else 0f,
        animationSpec = tween(durationMillis = 180, easing = RsEaseOut),
        label = "frostedPanelEnter",
    )

    val marginPx = with(density) { 12.dp.toPx() }
    val gapPx = with(density) { 6.dp.toPx() }
    val relAnchorLeft = anchorBoundsInRoot.left - rootOrigin.x
    val relAnchorRight = anchorBoundsInRoot.right - rootOrigin.x
    val relAnchorTop = anchorBoundsInRoot.top - rootOrigin.y
    val relAnchorBottom = anchorBoundsInRoot.bottom - rootOrigin.y

    val cardW = cardSize.width.toFloat()
    val cardH = cardSize.height.toFloat()

    val preferredX = if (relAnchorLeft + cardW > rootSize.width - marginPx) {
        relAnchorRight - cardW
    } else {
        relAnchorLeft
    }
    val panelX = preferredX.coerceIn(marginPx, (rootSize.width - cardW - marginPx).coerceAtLeast(marginPx))
    val openAbove = cardH > 0f && (relAnchorBottom + gapPx + cardH > rootSize.height - marginPx) && (relAnchorTop - gapPx - cardH >= marginPx)
    val rawY = if (openAbove) relAnchorTop - gapPx - cardH else relAnchorBottom + gapPx
    val panelY = rawY.coerceIn(marginPx, (rootSize.height - cardH - marginPx).coerceAtLeast(marginPx))

    FrostedGlassSurface(
        backdropLayer = backdropLayer,
        offsetFromLayer = Offset(panelX, panelY),
        shape = FrostedTokens.DropdownShape,
        darkTheme = darkTheme,
        modifier = Modifier
            .offset { IntOffset(panelX.roundToInt(), panelY.roundToInt()) }
            .onSizeChanged { cardSize = it }
            .graphicsLayer {
                val scale = 0.94f + 0.06f * animProgress
                scaleX = scale
                scaleY = scale
                alpha = animProgress
                transformOrigin = TransformOrigin(0.5f, if (openAbove) 1f else 0f)
            }
            .widthIn(max = maxWidth)
            .heightIn(max = maxHeight),
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState()),
            content = content,
        )
    }
}

@Composable
private fun BoxScope.FrostedToastOverlay(
    message: String?,
    visible: Boolean,
    backdropLayer: GraphicsLayer,
    rootOrigin: Offset,
    rootSize: IntSize,
    darkTheme: Boolean,
) {
    val alpha by animateFloatAsState(
        targetValue = if (visible && !message.isNullOrEmpty()) 1f else 0f,
        animationSpec = tween(
            durationMillis = if (visible) 150 else 250,
            easing = LinearEasing,
        ),
        label = "frostedToastAlpha",
    )
    if (alpha <= 0.001f || message.isNullOrEmpty()) return

    val density = LocalDensity.current
    var pillOffset by remember { mutableStateOf(Offset.Zero) }
    val bottomPad = with(density) { (rootSize.height * 0.08f).toDp() }
    val horizPad = with(density) { (rootSize.width * 0.056f).toDp() }

    FrostedGlassSurface(
        backdropLayer = backdropLayer,
        offsetFromLayer = pillOffset - rootOrigin,
        shape = FrostedTokens.ToastShape,
        darkTheme = darkTheme,
        tintColor = if (darkTheme) FrostedTokens.DarkToastBg else FrostedTokens.LightToastBg,
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .padding(bottom = bottomPad, start = horizPad, end = horizPad)
            .defaultMinSize(minHeight = 44.dp)
            .onGloballyPositioned { pillOffset = it.positionInRoot() }
            .graphicsLayer { this.alpha = alpha },
    ) {
        Box(
            modifier = Modifier
                .defaultMinSize(minHeight = 44.dp)
                .padding(horizontal = 20.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = message,
                color = Color.White,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.Normal,
            )
        }
    }
}
