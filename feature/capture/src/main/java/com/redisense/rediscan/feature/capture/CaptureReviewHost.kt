package com.redisense.rediscan.feature.capture

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics

/**
 * Review opens immediately, but the attached preview owns the camera surface
 * until capture has published its completed file. Removing that surface sooner
 * closes the session and cancels the capture. The retained camera is invisible,
 * has no accessible controls and cannot receive review touches.
 */
@Composable
fun CaptureReviewHost(
    cameraVisible: Boolean,
    captureBusy: Boolean,
    camera: @Composable (presented: Boolean) -> Unit,
    review: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize()
                .graphicsLayer { alpha = if (cameraVisible) 1f else 0f }
                .then(if (cameraVisible) Modifier else Modifier.clearAndSetSemantics {}),
        ) { camera(cameraVisible) }
        if (!cameraVisible) {
            // A separate shield intercepts blank-area touches without consuming
            // gestures belonging to the review controls drawn above it.
            Box(Modifier.fillMaxSize().background(Color(0xFF141518)).pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent().changes.forEach { it.consume() }
                }
            })
            Box(Modifier.fillMaxSize()) { review() }
        }
    }
}
