package com.example.spatial

import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.webkit.WebView
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.hypot

/**
 * Bridges HandLab's air-pinch cursor into live Android [WebView] instances (YouTube, Browser)
 * and interactive Compose spatial buttons so every window can be clicked and inertia-scrolled
 * cleanly with hand gestures.
 */
class SpatialTouchBridge {
  private val webViews = ConcurrentHashMap<String, WeakReference<WebView>>()
  private val webViewBounds = ConcurrentHashMap<String, RectF>()

  // Interactive Compose hit targets (dock icons, close buttons, grab bars, toggles, etc.)
  data class HitTarget(
    val id: String,
    val bounds: RectF,
    val zIndex: Float,
    val onPinchClick: () -> Unit,
  )

  private val hitTargets = ConcurrentHashMap<String, HitTarget>()

  private var activeWebViewWindowId: String? = null
  private var downTimeMs: Long = 0L
  private var downLocalX: Float = 0f
  private var downLocalY: Float = 0f
  private var dragStarted: Boolean = false

  fun registerWebView(windowId: String, webView: WebView) {
    webViews[windowId] = WeakReference(webView)
  }

  fun unregisterWebView(windowId: String) {
    webViews.remove(windowId)
    webViewBounds.remove(windowId)
    if (activeWebViewWindowId == windowId) {
      activeWebViewWindowId = null
      dragStarted = false
    }
  }

  fun updateWebViewBounds(windowId: String, left: Float, top: Float, right: Float, bottom: Float) {
    val rect = webViewBounds.getOrPut(windowId) { RectF() }
    rect.set(left, top, right, bottom)
  }

  fun registerHitTarget(
    id: String,
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    zIndex: Float,
    onPinchClick: () -> Unit,
  ) {
    val existing = hitTargets[id]
    if (existing != null) {
      existing.bounds.set(left, top, right, bottom)
      hitTargets[id] = existing.copy(zIndex = zIndex, onPinchClick = onPinchClick)
    } else {
      hitTargets[id] = HitTarget(id, RectF(left, top, right, bottom), zIndex, onPinchClick)
    }
  }

  fun unregisterHitTarget(id: String) {
    hitTargets.remove(id)
  }

  fun findHoveredTargetId(screenX: Float, screenY: Float): String? {
    var bestId: String? = null
    var bestZ = Float.NEGATIVE_INFINITY
    for (target in hitTargets.values) {
      if (target.bounds.contains(screenX, screenY) && target.zIndex >= bestZ) {
        bestZ = target.zIndex
        bestId = target.id
      }
    }
    return bestId
  }

  /**
   * Attempts to fire a Compose spatial button click at [(screenX, screenY)].
   * Returns true if a registered hit target consumed the pinch.
   */
  fun tryClickHitTarget(screenX: Float, screenY: Float): Boolean {
    var bestTarget: HitTarget? = null
    var bestZ = Float.NEGATIVE_INFINITY
    for (target in hitTargets.values) {
      if (target.bounds.contains(screenX, screenY) && target.zIndex >= bestZ) {
        bestZ = target.zIndex
        bestTarget = target
      }
    }
    if (bestTarget != null) {
      bestTarget.onPinchClick()
      return true
    }
    return false
  }

  /**
   * Dispatches synthetic ACTION_DOWN to the topmost WebView containing [(screenX, screenY)].
   */
  fun onWebViewPinchDown(windowId: String, screenX: Float, screenY: Float): Boolean {
    val webView = webViews[windowId]?.get() ?: return false
    val bounds = webViewBounds[windowId] ?: return false
    if (!bounds.contains(screenX, screenY) || bounds.width() <= 1f || bounds.height() <= 1f) {
      return false
    }

    val localX = ((screenX - bounds.left) / bounds.width()) * webView.width
    val localY = ((screenY - bounds.top) / bounds.height()) * webView.height
    val now = SystemClock.uptimeMillis()

    activeWebViewWindowId = windowId
    downTimeMs = now
    downLocalX = localX
    downLocalY = localY
    dragStarted = false

    val event = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, localX, localY, 0)
    try {
      webView.dispatchTouchEvent(event)
    } finally {
      event.recycle()
    }
    return true
  }

  /**
   * Dispatches synthetic ACTION_MOVE into the active WebView once movement exceeds the crisp-tap
   * deadzone, enabling smooth inertia scrolling on YouTube & web pages.
   */
  fun onWebViewPinchMove(screenX: Float, screenY: Float) {
    val windowId = activeWebViewWindowId ?: return
    val webView = webViews[windowId]?.get() ?: return
    val bounds = webViewBounds[windowId] ?: return
    if (bounds.width() <= 1f || bounds.height() <= 1f) return

    val localX = (((screenX - bounds.left) / bounds.width()) * webView.width).coerceIn(0f, webView.width.toFloat())
    val localY = (((screenY - bounds.top) / bounds.height()) * webView.height).coerceIn(0f, webView.height.toFloat())

    if (!dragStarted) {
      if (hypot(localX - downLocalX, localY - downLocalY) < TAP_DEADZONE_PX) {
        return
      }
      dragStarted = true
    }

    val now = SystemClock.uptimeMillis()
    val event = MotionEvent.obtain(downTimeMs, now, MotionEvent.ACTION_MOVE, localX, localY, 0)
    try {
      webView.dispatchTouchEvent(event)
    } finally {
      event.recycle()
    }
  }

  /**
   * Dispatches synthetic ACTION_UP to complete a crisp tap or release an inertia scroll fling.
   */
  fun onWebViewPinchUp(screenX: Float, screenY: Float) {
    val windowId = activeWebViewWindowId ?: return
    activeWebViewWindowId = null
    val webView = webViews[windowId]?.get() ?: return
    val bounds = webViewBounds[windowId] ?: return
    if (bounds.width() <= 1f || bounds.height() <= 1f) return

    val localX =
      if (dragStarted) {
        (((screenX - bounds.left) / bounds.width()) * webView.width).coerceIn(0f, webView.width.toFloat())
      } else {
        downLocalX
      }
    val localY =
      if (dragStarted) {
        (((screenY - bounds.top) / bounds.height()) * webView.height).coerceIn(0f, webView.height.toFloat())
      } else {
        downLocalY
      }

    val now = SystemClock.uptimeMillis()
    val event = MotionEvent.obtain(downTimeMs, now, MotionEvent.ACTION_UP, localX, localY, 0)
    try {
      webView.dispatchTouchEvent(event)
    } finally {
      event.recycle()
    }
    dragStarted = false
  }

  fun cancelActiveWebViewTouch() {
    val windowId = activeWebViewWindowId ?: return
    activeWebViewWindowId = null
    dragStarted = false
    val webView = webViews[windowId]?.get() ?: return
    val now = SystemClock.uptimeMillis()
    val event = MotionEvent.obtain(downTimeMs, now, MotionEvent.ACTION_CANCEL, downLocalX, downLocalY, 0)
    try {
      webView.dispatchTouchEvent(event)
    } finally {
      event.recycle()
    }
  }

  fun isTouchingWebView(): Boolean = activeWebViewWindowId != null

  private companion object {
    const val TAP_DEADZONE_PX = 16f
  }
}
