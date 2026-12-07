package com.example.tracking

import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.min

/**
 * Display-refresh-rate cursor interpolator & motion predictor.
 *
 * Decouples the 60-120 Hz Compose render loop from the 30 fps ML tracking rate:
 * 1. Estimates velocity across tracking frames with low-pass damping so jitter never explodes.
 * 2. Predicts forward along velocity by [predictionStrength] * clamped lead time between ML frames.
 * 3. Smoothly interpolates toward the predicted target using frame-rate-independent exponential decay.
 * 4. Holds last position and eases out smoothly if tracking drops briefly, avoiding abrupt snaps.
 *
 * Strictly zero allocations in [step].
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
  ) {
    val safeDt = dtSec.coerceIn(0.001f, 0.05f)

    // Smoothly animate pinch visual feedback at display refresh rate
    val pinchTarget = if (isPinching && hasHand) 1f else 0f
    val pinchAlpha = 1f - exp(-22f * safeDt)
    pinchVisualProgress += (pinchTarget - pinchVisualProgress) * pinchAlpha

    if (hasHand) {
      dropoutElapsedSec = 0f
      isHoldingDropout = false

      if (!initialized) {
        initialized = true
        x = trackedScreenX
        y = trackedScreenY
        targetX = trackedScreenX
        targetY = trackedScreenY
        velocityX = 0f
        velocityY = 0f
        lastSequenceId = trackingSequenceId
        lastTrackTimeNs = frameTimeNanos
      } else if (trackingSequenceId != lastSequenceId) {
        val trackDtSec = ((frameTimeNanos - lastTrackTimeNs) * 1e-9).toFloat()
        if (trackDtSec in 0.004f..0.25f) {
          val rawVx = (trackedScreenX - targetX) / trackDtSec
          val rawVy = (trackedScreenY - targetY) / trackDtSec

          // Clamp velocity to avoid single-frame landmark glitches shooting off-screen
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

          // Low-pass filter velocity estimate so micro-jitter doesn't cause overshoot
          val velBlend = 0.55f
          velocityX += (clampedVx - velocityX) * velBlend
          velocityY += (clampedVy - velocityY) * velBlend
        } else if (trackDtSec > 0.25f) {
          velocityX = 0f
          velocityY = 0f
        }

        targetX = trackedScreenX
        targetY = trackedScreenY
        lastSequenceId = trackingSequenceId
        lastTrackTimeNs = frameTimeNanos
      }

      // Predict forward between ML frames without unbounded extrapolation
      val timeSinceTrackSec =
        ((frameTimeNanos - lastTrackTimeNs) * 1e-9).toFloat().coerceIn(0f, MAX_LEAD_WINDOW_SEC)
      val clampedStrength = predictionStrength.coerceIn(0f, 1f)
      val leadSec = min(timeSinceTrackSec + BASE_LATENCY_LEAD_SEC, MAX_LEAD_WINDOW_SEC) * clampedStrength

      // Reduce prediction slightly while pinching for rock-steady precision placement
      val effectiveLead = if (isPinching) leadSec * 0.65f else leadSec
      val predictedX = (targetX + velocityX * effectiveLead).coerceIn(0f, maxOf(1f, viewWidth))
      val predictedY = (targetY + velocityY * effectiveLead).coerceIn(0f, maxOf(1f, viewHeight))

      // Exponential critically-smooth tracking at display refresh rate
      val followRate = if (isPinching) 32f else 28f
      val followAlpha = 1f - exp(-followRate * safeDt)
      x += (predictedX - x) * followAlpha
      y += (predictedY - y) * followAlpha

      // Ease in visibility quickly
      val fadeInAlpha = 1f - exp(-24f * safeDt)
      visibilityAlpha += (1f - visibilityAlpha) * fadeInAlpha
      isVisible = visibilityAlpha > 0.01f
    } else if (initialized) {
      dropoutElapsedSec += safeDt

      // Dampen residual velocity quickly so cursor glides to a gentle stop instead of drifting
      val damp = exp(-14f * safeDt)
      velocityX *= damp
      velocityY *= damp
      x = (x + velocityX * safeDt * 0.35f).coerceIn(0f, maxOf(1f, viewWidth))
      y = (y + velocityY * safeDt * 0.35f).coerceIn(0f, maxOf(1f, viewHeight))

      if (dropoutElapsedSec <= DROPOUT_HOLD_SEC) {
        // Hold steady during brief occlusions / fast motion dropouts
        isHoldingDropout = true
        isVisible = true
      } else {
        isHoldingDropout = true
        val fadeProgress =
          ((dropoutElapsedSec - DROPOUT_HOLD_SEC) / DROPOUT_EASE_OUT_SEC).coerceIn(0f, 1f)
        // Cubic smoothstep ease-out
        val smooth = fadeProgress * fadeProgress * (3f - 2f * fadeProgress)
        visibilityAlpha = 1f - smooth
        if (fadeProgress >= 1f) {
          visibilityAlpha = 0f
          isVisible = false
          isHoldingDropout = false
          initialized = false
          velocityX = 0f
          velocityY = 0f
        }
      }
    } else {
      visibilityAlpha = 0f
      isVisible = false
      isHoldingDropout = false
    }
  }

  private companion object {
    const val BASE_LATENCY_LEAD_SEC = 0.016f
    const val MAX_LEAD_WINDOW_SEC = 0.055f
    const val DROPOUT_HOLD_SEC = 0.16f
    const val DROPOUT_EASE_OUT_SEC = 0.22f
  }
}
