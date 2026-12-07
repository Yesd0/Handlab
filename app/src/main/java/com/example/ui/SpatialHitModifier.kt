package com.example.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import com.example.spatial.SpatialTouchBridge

/**
 * Registers a Compose element's root-space screen bounds with [SpatialTouchBridge] so air-pinch
 * gestures from the hand cursor click it seamlessly alongside standard touch.
 */
fun Modifier.spatialPinchTarget(
  id: String,
  touchBridge: SpatialTouchBridge,
  zIndex: Float = 10f,
  enabled: Boolean = true,
  onPinchClick: () -> Unit,
): Modifier = composed {
  val latestClick by rememberUpdatedState(onPinchClick)

  DisposableEffect(id, enabled) {
    if (!enabled) {
      touchBridge.unregisterHitTarget(id)
    }
    onDispose {
      touchBridge.unregisterHitTarget(id)
    }
  }

  if (!enabled) {
    this
  } else {
    this.onGloballyPositioned { coords ->
      val rect = coords.boundsInRoot()
      if (rect.width > 0f && rect.height > 0f) {
        touchBridge.registerHitTarget(
          id = id,
          left = rect.left,
          top = rect.top,
          right = rect.right,
          bottom = rect.bottom,
          zIndex = zIndex,
          onPinchClick = { latestClick() },
        )
      }
    }
  }
}
