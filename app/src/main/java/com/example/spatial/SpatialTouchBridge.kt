package com.example.spatial

import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.webkit.WebView
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap

/**
 * Bridges HandLab's air-pinch gestures into live Android [WebView] instances (Desktop YouTube,
 * Desktop Web) and interactive Compose spatial buttons:
 * - Single Pinch -> Crisp click/tap ([dispatchWebViewSingleClick]) — never accidentally scrolls!
 * - Double Pinch + Drag -> Continuous smooth inertia scrolling ([onWebViewScrollDown]/[Move]/[Up]).
 */
class SpatialTouchBridge {
  private val webViews = ConcurrentHashMap<String, WeakReference<WebView>>()
  private val webViewBounds = ConcurrentHashMap<String, RectF>()

  data class HitTarget(
    val id: String,
    val bounds: RectF,
    val zIndex: Float,
    val onPinchClick: () -> Unit,
  )

  private val hitTargets = ConcurrentHashMap<String, HitTarget>()

  private var activeScrollWindowId: String? = null
  private var scrollDownTimeMs: Long = 0L

  fun registerWebView(windowId: String, webView: WebView) {
    webViews[windowId] = WeakReference(webView)
  }

  fun unregisterWebView(windowId: String) {
    webViews.remove(windowId)
    webViewBounds.remove(windowId)
    if (activeScrollWindowId == windowId) {
      activeScrollWindowId = null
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
   * Single-Pinch Click: dispatches a crisp synthetic tap (ACTION_DOWN + ACTION_UP) directly at
   * the Anti-Dip aim point inside the WebView without triggering accidental scrolls.
   */
  fun dispatchWebViewSingleClick(windowId: String, screenX: Float, screenY: Float): Boolean {
    val webView = webViews[windowId]?.get() ?: return false
    val bounds = webViewBounds[windowId] ?: return false
    if (!bounds.contains(screenX, screenY) || bounds.width() <= 1f || bounds.height() <= 1f) {
      return false
    }

    val localX = ((screenX - bounds.left) / bounds.width()) * webView.width
    val localY = ((screenY - bounds.top) / bounds.height()) * webView.height
    val now = SystemClock.uptimeMillis()

    val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, localX, localY, 0)
    val up = MotionEvent.obtain(now, now + 24L, MotionEvent.ACTION_UP, localX, localY, 0)
    try {
      webView.dispatchTouchEvent(down)
      webView.dispatchTouchEvent(up)
    } finally {
      down.recycle()
      up.recycle()
    }
    return true
  }

  /**
   * Double-Pinch Scroll Start: begins a smooth synthetic scroll gesture inside the WebView.
   */
  fun onWebViewScrollDown(windowId: String, screenX: Float, screenY: Float): Boolean {
    val webView = webViews[windowId]?.get() ?: return false
    val bounds = webViewBounds[windowId] ?: return false
    if (!bounds.contains(screenX, screenY) || bounds.width() <= 1f || bounds.height() <= 1f) {
      return false
    }

    val localX = ((screenX - bounds.left) / bounds.width()) * webView.width
    val localY = ((screenY - bounds.top) / bounds.height()) * webView.height
    val now = SystemClock.uptimeMillis()

    activeScrollWindowId = windowId
    scrollDownTimeMs = now

    val event = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, localX, localY, 0)
    try {
      webView.dispatchTouchEvent(event)
    } finally {
      event.recycle()
    }
    return true
  }

  /**
   * Double-Pinch Scroll Move: streams continuous ACTION_MOVE events for buttery inertia scrolling.
   */
  fun onWebViewScrollMove(screenX: Float, screenY: Float) {
    val windowId = activeScrollWindowId ?: return
    val webView = webViews[windowId]?.get() ?: return
    val bounds = webViewBounds[windowId] ?: return
    if (bounds.width() <= 1f || bounds.height() <= 1f) return

    val localX = (((screenX - bounds.left) / bounds.width()) * webView.width).coerceIn(0f, webView.width.toFloat())
    val localY = (((screenY - bounds.top) / bounds.height()) * webView.height).coerceIn(0f, webView.height.toFloat())
    val now = SystemClock.uptimeMillis()

    val event = MotionEvent.obtain(scrollDownTimeMs, now, MotionEvent.ACTION_MOVE, localX, localY, 0)
    try {
      webView.dispatchTouchEvent(event)
    } finally {
      event.recycle()
    }
  }

  /**
   * Double-Pinch Scroll Release: finishes scroll gesture with native WebView fling momentum.
   */
  fun onWebViewScrollUp(screenX: Float, screenY: Float) {
    val windowId = activeScrollWindowId ?: return
    activeScrollWindowId = null
    val webView = webViews[windowId]?.get() ?: return
    val bounds = webViewBounds[windowId] ?: return
    if (bounds.width() <= 1f || bounds.height() <= 1f) return

    val localX = (((screenX - bounds.left) / bounds.width()) * webView.width).coerceIn(0f, webView.width.toFloat())
    val localY = (((screenY - bounds.top) / bounds.height()) * webView.height).coerceIn(0f, webView.height.toFloat())
    val now = SystemClock.uptimeMillis()

    val event = MotionEvent.obtain(scrollDownTimeMs, now, MotionEvent.ACTION_UP, localX, localY, 0)
    try {
      webView.dispatchTouchEvent(event)
    } finally {
      event.recycle()
    }
  }

  fun cancelActiveWebViewTouch() {
    val windowId = activeScrollWindowId ?: return
    activeScrollWindowId = null
    val webView = webViews[windowId]?.get() ?: return
    val now = SystemClock.uptimeMillis()
    val event = MotionEvent.obtain(scrollDownTimeMs, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
    try {
      webView.dispatchTouchEvent(event)
    } finally {
      event.recycle()
    }
  }

  fun isScrollingWebView(): Boolean = activeScrollWindowId != null
}
