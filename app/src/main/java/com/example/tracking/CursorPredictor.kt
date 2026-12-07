package com.example.tracking

import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.min

/**
 * Display-refresh-rate cursor interpolator, motion predictor, ergonomic active-zone mapper,
 * and Anti-Dip aim-lock buffer.
 *
 * Strictly zero allocations in [step] and [sampleAimAnchor].
 */
class CursorPredictor {
  var x: Float = 0f
    private set
  var y: Float = 0f
    private set
  var visibilityAlpha: Float = 0f
    private set
  var pinchVisualProgress: Float = 0f
    private set
  var isVisible: Boolean = false
    private set
  var isHoldingDropout: Boolean = false
    private set

  private var initialized = false
  private var lastSequenceId = -1L
  private var lastTrackTimeNs = 0L

  private var targetX = 0f
  private var targetY = 0f
  private var velocityX = 0f
  private var velocityY = 0f
  private var dropoutElapsedSec = 0f

  // Zero-allocation circular history for Anti-Dip Aim Lock (stores last ~120ms of smooth cursor poses)
  private val histX = FloatArray(HISTORY_CAPACITY)
  private val histY = FloatArray(HISTORY_CAPACITY)
  private val histTimeNs = LongArray(HISTORY_CAPACITY)
  private var histHead = 0
  private var histCount = 0

  fun reset() {
    initialized = false
    lastSequenceId = -1L
    lastTrackTimeNs = 0L
    x = 0f
    y = 0f
    targetX = 0f
    targetY = 0f
    velocityX = 0f
    velocityY = 0f
    visibilityAlpha = 0f
    pinchVisualProgress = 0f
    dropoutElapsedSec = 0f
    isVisible = false
    isHoldingDropout = false
    histHead = 0
    histCount = 0
  }

  /**
   * Returns the cursor position from [lookbackMs] ago so pinch clicks land on the user's
   * pre-pinch aim point instead of dipping downward as thumb & index close together.
   */
  fun sampleAimAnchor(nowNs: Long, lookbackMs: Long, outXY: FloatArray) {
    if (histCount == 0) {
      outXY[0] = x
      outXY[1] = y
      return
    }
    val targetTimeNs = nowNs - lookbackMs * 1_000_000L
    var bestIdx = (histHead - 1 + HISTORY_CAPACITY) % HISTORY_CAPACITY
    var bestDiff = Long.MAX_VALUE

    for (i in 0 until histCount) {
      val idx = (histHead - 1 - i + HISTORY_CAPACITY) % HISTORY_CAPACITY
      val diff = kotlin.math.abs(histTimeNs[idx] - targetTimeNs)
      if (diff < bestDiff) {
        bestDiff = diff
        bestIdx = idx
      }
    }
    outXY[0] = histX[bestIdx]
    outXY[1] = histY[bestIdx]
  }

  /**
   * Advances cursor kinematics by one display refresh frame.
   */
  fun step(
    frameTimeNanos: Long,
    dtSec: Float,
    hasHand: Boolean,
    trackedScreenX: Float,
    trackedScreenY: Float,
    trackingSequenceId: Long,
    predictionStrength: Float,
    isPinching: Boolean,
    viewWidth: Float,
    viewHeight: Float,
    ergonomicZoneEnabled: Boolean = false,
  ) {
    val safeDt = dtSec.coerceIn(0.001f, 0.05f)

    // Smoothly animate pinch visual feedback at display refresh rate
    val pinchTarget = if (isPinching && hasHand) 1f else 0f
    val pinchAlpha = 1f - exp(-22f * safeDt)
    pinchVisualProgress += (pinchTarget - pinchVisualProgress) * pinchAlpha

    if (hasHand) {
      dropoutElapsedSec = 0f
      isHoldingDropout = false

      val mappedX: Float
      val mappedY: Float
      if (ergonomicZoneEnabled && viewWidth > 1f && viewHeight > 1f) {
        mappedX = remapErgonomicAxis(trackedScreenX, viewWidth, ERGONOMIC_ZONE_FRACTION)
        mappedY = remapErgonomicAxis(trackedScreenY, viewHeight, ERGONOMIC_ZONE_FRACTION)
      } else {
        mappedX = trackedScreenX
        mappedY = trackedScreenY
      }

      if (!initialized) {
        initialized = true
        x = mappedX
        y = mappedY
        targetX = mappedX
        targetY = mappedY
        velocityX = 0f
        velocityY = 0f
        lastSequenceId = trackingSequenceId
        lastTrackTimeNs = frameTimeNanos
      } else if (trackingSequenceId != lastSequenceId) {
        val trackDtSec = ((frameTimeNanos - lastTrackTimeNs) * 1e-9).toFloat()
        if (trackDtSec in 0.004f..0.25f) {
          val rawVx = (mappedX - targetX) / trackDtSec
          val rawVy = (mappedY - targetY) / trackDtSec

          val maxSpeed = maxOf(viewWidth, viewHeight, 1080f) * 3.5f
          val speed = hypot(rawVx, rawVy)
          val clampedVx: Float
          val clampedVy: Float
          if (speed > maxSpeed && speed > 1e-3f) {
            val scale = maxSpeed / speed
            clampedVx = rawVx * scale
            clampedVy = rawVy * scale
          } else {
            clampedVx = rawVx
            clampedVy = rawVy
          }

          val velBlend = 0.55f
          velocityX += (clampedVx - velocityX) * velBlend
          velocityY += (clampedVy - velocityY) * velBlend
        } else if (trackDtSec > 0.25f) {
          velocityX = 0f
          velocityY = 0f
        }

        targetX = mappedX
        targetY = mappedY
        lastSequenceId = trackingSequenceId
        lastTrackTimeNs = frameTimeNanos
      }

      val timeSinceTrackSec =
        ((frameTimeNanos - lastTrackTimeNs) * 1e-9).toFloat().coerceIn(0f, MAX_LEAD_WINDOW_SEC)
      val clampedStrength = predictionStrength.coerceIn(0f, 1f)
      val leadSec = min(timeSinceTrackSec + BASE_LATENCY_LEAD_SEC, MAX_LEAD_WINDOW_SEC) * clampedStrength

      val effectiveLead = if (isPinching) leadSec * 0.55f else leadSec
      val predictedX = (targetX + velocityX * effectiveLead).coerceIn(0f, maxOf(1f, viewWidth))
      val predictedY = (targetY + velocityY * effectiveLead).coerceIn(0f, maxOf(1f, viewHeight))

      val followRate = if (isPinching) 30f else 28f
      val followAlpha = 1f - exp(-followRate * safeDt)
      x += (predictedX - x) * followAlpha
      y += (predictedY - y) * followAlpha

      recordHistory(x, y, frameTimeNanos)

      val fadeInAlpha = 1f - exp(-24f * safeDt)
      visibilityAlpha += (1f - visibilityAlpha) * fadeInAlpha
      isVisible = visibilityAlpha > 0.01f
    } else if (initialized) {
      dropoutElapsedSec += safeDt

      val damp = exp(-14f * safeDt)
      velocityX *= damp
      velocityY *= damp
      x = (x + velocityX * safeDt * 0.35f).coerceIn(0f, maxOf(1f, viewWidth))
      y = (y + velocityY * safeDt * 0.35f).coerceIn(0f, maxOf(1f, viewHeight))

      if (dropoutElapsedSec <= DROPOUT_HOLD_SEC) {
        isHoldingDropout = true
        isVisible = true
      } else {
        isHoldingDropout = true
        val fadeProgress =
          ((dropoutElapsedSec - DROPOUT_HOLD_SEC) / DROPOUT_EASE_OUT_SEC).coerceIn(0f, 1f)
        val smooth = fadeProgress * fadeProgress * (3f - 2f * fadeProgress)
        visibilityAlpha = 1f - smooth
        if (fadeProgress >= 1f) {
          visibilityAlpha = 0f
          isVisible = false
          isHoldingDropout = false
          initialized = false
          velocityX = 0f
          velocityY = 0f
          histCount = 0
        }
      }
    } else {
      visibilityAlpha = 0f
      isVisible = false
      isHoldingDropout = false
    }
  }

  private fun recordHistory(px: Float, py: Float, timeNs: Long) {
    histX[histHead] = px
    histY[histHead] = py
    histTimeNs[histHead] = timeNs
    histHead = (histHead + 1) % HISTORY_CAPACITY
    if (histCount < HISTORY_CAPACITY) {
      histCount++
    }
  }

  private fun remapErgonomicAxis(coord: Float, extent: Float, activeFraction: Float): Float {
    val norm = coord / extent
    val margin = (1f - activeFraction) * 0.5f
    val expanded = ((norm - margin) / activeFraction).coerceIn(0f, 1f)
    return expanded * extent
  }

  private companion object {
    const val BASE_LATENCY_LEAD_SEC = 0.016f
    const val MAX_LEAD_WINDOW_SEC = 0.055f
    const val DROPOUT_HOLD_SEC = 0.16f
    const val DROPOUT_EASE_OUT_SEC = 0.22f
    const val ERGONOMIC_ZONE_FRACTION = 0.72f
    const val HISTORY_CAPACITY = 16
  }
}
