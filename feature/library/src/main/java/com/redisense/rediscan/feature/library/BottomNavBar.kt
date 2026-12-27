package com.redisense.rediscan.feature.library

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import com.redisense.rediscan.core.ui.R as CoreUiR
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redisense.rediscan.core.ui.FrostedFloatingPillBar
import com.redisense.rediscan.core.ui.RsSineInOut80
import com.redisense.rediscan.core.ui.rsRippleConfiguration

enum class BottomNavTab { LIBRARY, RECENTS, TRASH, SETTINGS }

/**
 * Floating frosted-glass pill navigation bar.
 * Floats above full-bleed scrollable content with live backdrop blur.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BottomNavBar(
    selected: BottomNavTab,
    onSelect: (BottomNavTab) -> Unit,
    backdropLayer: GraphicsLayer? = null,
    offsetFromLayer: Offset = Offset.Zero,
    modifier: Modifier = Modifier,
) {
    LibraryChrome {
        CompositionLocalProvider(LocalRippleConfiguration provides rsRippleConfiguration(isDark = true)) {
            FrostedFloatingPillBar(
                backdropLayer = backdropLayer,
                offsetFromLayer = offsetFromLayer,
                shape = CircleShape,
                modifier = modifier
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 10.dp)
                    .fillMaxWidth()
                    .height(64.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .fillMaxHeight()
                        .padding(horizontal = 6.dp, vertical = 5.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FloatingNavItem(
                        label = "Library",
                        selectedIcon = Icons.Filled.Folder,
                        unselectedIcon = Icons.Outlined.Folder,
                        isSelected = selected == BottomNavTab.LIBRARY,
                        onClick = { onSelect(BottomNavTab.LIBRARY) },
                        modifier = Modifier.weight(1f),
                    )
                    FloatingNavItem(
                        label = "Recents",
                        painter = painterResource(CoreUiR.drawable.ic_rs_recent),
                        isSelected = selected == BottomNavTab.RECENTS,
                        onClick = { onSelect(BottomNavTab.RECENTS) },
                        modifier = Modifier.weight(1f),
                    )
                    FloatingNavItem(
                        label = "Trash",
                        painter = painterResource(CoreUiR.drawable.ic_rs_trash),
                        isSelected = selected == BottomNavTab.TRASH,
                        onClick = { onSelect(BottomNavTab.TRASH) },
                        modifier = Modifier.weight(1f),
                    )
                    FloatingNavItem(
                        label = "Settings",
                        painter = painterResource(CoreUiR.drawable.ic_rs_settings),
                        isSelected = selected == BottomNavTab.SETTINGS,
                        onClick = { onSelect(BottomNavTab.SETTINGS) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun FloatingNavItem(
    label: String,
    selectedIcon: ImageVector? = null,
    unselectedIcon: ImageVector? = null,
    painter: Painter? = null,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.95f else 1f,
        animationSpec = tween(120, easing = RsSineInOut80),
        label = "navTabPressScale",
    )
    val selectBounce = remember { Animatable(1f) }
    LaunchedEffect(isSelected) {
        if (isSelected) {
            selectBounce.animateTo(1.08f, tween(110, easing = RsSineInOut80))
            selectBounce.animateTo(1f, tween(130, easing = RsSineInOut80))
        }
    }
    val pillProgress by animateFloatAsState(
        targetValue = if (isSelected) 1f else 0f,
        animationSpec = tween(240, easing = RsSineInOut80),
        label = "navTabPillProgress",
    )
    val borderColor by animateColorAsState(
        targetValue = if (isSelected) Color.White.copy(alpha = 0.14f) else Color.Transparent,
        animationSpec = tween(240, easing = RsSineInOut80),
        label = "navTabPillBorder",
    )
    val contentColor by animateColorAsState(
        targetValue = if (isSelected) Color.White else Color(0xFFB8B8BE),
        animationSpec = tween(200, easing = RsSineInOut80),
        label = "navTabContentColor",
    )
    val itemShape = RoundedCornerShape(28.dp)
    Box(
        modifier = modifier
            .fillMaxHeight()
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .clip(itemShape)
            .background(Color(0xFF4A4A4E).copy(alpha = 0.58f * pillProgress))
            .background(
                Brush.verticalGradient(
                    listOf(
                        Color.White.copy(alpha = 0.14f * pillProgress),
                        Color.White.copy(alpha = 0.04f * pillProgress),
                    ),
                ),
            )
            .border(1.dp, borderColor, itemShape)
            .semantics { this.selected = isSelected }
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(bounded = true),
                role = Role.Tab,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.graphicsLayer {
                val s = selectBounce.value
                scaleX = s
                scaleY = s
            },
        ) {
            if (painter != null) {
                Icon(
                    painter = painter,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(22.dp),
                )
            } else if (selectedIcon != null && unselectedIcon != null) {
                Icon(
                    imageVector = if (isSelected) selectedIcon else unselectedIcon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(22.dp),
                )
            }
            Text(
                text = label,
                color = contentColor,
                fontSize = 11.sp,
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
