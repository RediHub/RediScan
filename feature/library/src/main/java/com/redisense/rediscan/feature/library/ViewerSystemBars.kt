package com.redisense.rediscan.feature.library

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.View
import android.view.ViewTreeObserver
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/** A zoomed viewer owns immersion only until zoom-out or leaving the viewer. */
@Composable
internal fun ViewerSystemBars(hidden: Boolean) {
    val view = LocalView.current
    val window = view.context.viewerActivity()?.window ?: return
    val lifecycleOwner = LocalLifecycleOwner.current
    val desiredHidden by rememberUpdatedState(hidden)
    val controller = remember(window, view) { WindowCompat.getInsetsController(window, view) }
    val previousBehavior = remember(controller) { controller.systemBarsBehavior }
    DisposableEffect(view, controller, lifecycleOwner) {
        val insets = ViewCompat.getRootWindowInsets(view)
        val statusBars = WindowInsetsCompat.Type.statusBars()
        val navigationBars = WindowInsetsCompat.Type.navigationBars()
        val statusWasVisible = insets?.isVisible(statusBars) != false
        val navigationWasVisible = insets?.isVisible(navigationBars) != false
        val applyDesired = Runnable { setViewerSystemBars(controller, desiredHidden, previousBehavior) }
        val focusListener = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
            if (focused) view.post(applyDesired)
        }
        val attachListener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { v.post(applyDesired) }
            override fun onViewDetachedFromWindow(v: View) = Unit
        }
        val lifecycleObserver = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) view.post(applyDesired)
        }
        view.viewTreeObserver.addOnWindowFocusChangeListener(focusListener)
        view.addOnAttachStateChangeListener(attachListener)
        lifecycleOwner.lifecycle.addObserver(lifecycleObserver)
        view.post(applyDesired)
        onDispose {
            view.removeCallbacks(applyDesired)
            if (view.viewTreeObserver.isAlive) view.viewTreeObserver.removeOnWindowFocusChangeListener(focusListener)
            view.removeOnAttachStateChangeListener(attachListener)
            lifecycleOwner.lifecycle.removeObserver(lifecycleObserver)
            controller.systemBarsBehavior = previousBehavior
            if (statusWasVisible) controller.show(statusBars) else controller.hide(statusBars)
            if (navigationWasVisible) controller.show(navigationBars) else controller.hide(navigationBars)
        }
    }
    LaunchedEffect(controller, hidden) { setViewerSystemBars(controller, hidden, previousBehavior) }
}

private fun setViewerSystemBars(controller: WindowInsetsControllerCompat, hidden: Boolean, previousBehavior: Int) {
    controller.systemBarsBehavior = if (hidden)
        WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE else previousBehavior
    if (hidden) controller.hide(WindowInsetsCompat.Type.systemBars())
    else controller.show(WindowInsetsCompat.Type.systemBars())
}

private tailrec fun Context.viewerActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> if (baseContext === this) null else baseContext.viewerActivity()
    else -> null
}
