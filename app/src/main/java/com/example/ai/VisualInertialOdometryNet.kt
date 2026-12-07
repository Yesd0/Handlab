package com.example.ai

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Ultra-lightweight on-device Visual-Inertial Odometry (VIO) + Neural Stationary-Gate model.
 *
 * Extracts a tiny 24x18 luma grid from live camera frames with zero allocations, computes
 * quadrant optical flow (translation + radial zoom/divergence for walking forward/backward),
 * subtracts pure gyroscope rotation flow, and runs a tiny neural ZUPT gate to classify
 * stationary vs walking motion cleanly without IMU drift explosion.
 */
class VisualInertialOdometryNet {
  private val currGrid = FloatArray(GRID_W * GRID_H)
  private val prevGrid = FloatArray(GRID_W * GRID_H)
  private val rowPixels = IntArray(GRID_W)
  private var hasPrevGrid = false

  // Estimated camera-local translational velocity in meters/sec
  @Volatile var localVelX: Float = 0f
    private set
  @Volatile var localVelY: Float = 0f
    private set
  @Volatile var localVelZ: Float = 0f // +forward toward scene, -backward away from scene
    private set
  @Volatile var motionConfidence: Float = 0f
    private set
  @Volatile var statusLabel: String = "ANCHORED"
    private set

  fun reset() {
    hasPrevGrid = false
    localVelX = 0f
    localVelY = 0f
    localVelZ = 0f
    motionConfidence = 0f
    statusLabel = "ANCHORED"
  }

  /**
   * Processes one oriented camera frame alongside live gyroscope angular rate (rad/s) and
   * linear acceleration magnitude (m/s^2) to estimate forward/backward & lateral walking velocity.
   * Zero allocations on hot path.
   */
  fun processFrame(
    bitmap: Bitmap,
    dtSec: Float,
    gyroXRadSec: Float,
    gyroYRadSec: Float,
    linearAccelMag: Float,
    isFrontCamera: Boolean,
  ) {
    val safeDt = dtSec.coerceIn(0.015f, 0.25f)
    val bmpW = bitmap.width
    val bmpH = bitmap.height
    if (bmpW < GRID_W || bmpH < GRID_H) return

    // Sample a tiny 24x18 grayscale grid (strided point sampling: <0.15ms, zero allocation)
    val stepX = bmpW.toFloat() / GRID_W
    val stepY = bmpH.toFloat() / GRID_H
    for (gy in 0 until GRID_H) {
      val py = (gy * stepY + stepY * 0.5f).toInt().coerceIn(0, bmpH - 1)
      val rowBase = gy * GRID_W
      for (gx in 0 until GRID_W) {
        val px = (gx * stepX + stepX * 0.5f).toInt().coerceIn(0, bmpW - 1)
        val argb = bitmap.getPixel(px, py)
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        currGrid[rowBase + gx] = (0.299f * r + 0.587f * g + 0.114f * b) * (1f / 255f)
      }
    }

    if (!hasPrevGrid) {
      System.arraycopy(currGrid, 0, prevGrid, 0, currGrid.size)
      hasPrevGrid = true
      return
    }

    // Estimate optical flow in 4 quadrants via tiny Lucas-Kanade gradient least-squares (no alloc)
    var sumFlowX = 0f
    var sumFlowY = 0f
    var sumDivergence = 0f
    var validCells = 0

    val cx = (GRID_W - 1) * 0.5f
    val cy = (GRID_H - 1) * 0.5f

    for (gy in 2 until GRID_H - 2) {
      val row = gy * GRID_W
      for (gx in 2 until GRID_W - 2) {
        val idx = row + gx
        val ix = (currGrid[idx + 1] - currGrid[idx - 1]) * 0.5f
        val iy = (currGrid[idx + GRID_W] - currGrid[idx - GRID_W]) * 0.5f
        val it = currGrid[idx] - prevGrid[idx]
        val gradSq = ix * ix + iy * iy

        // Only trust textured cells (ignore flat featureless walls)
        if (gradSq > 0.0025f) {
          val denom = gradSq + 0.015f
          val vx = (-it * ix / denom).coerceIn(-1.5f, 1.5f)
          val vy = (-it * iy / denom).coerceIn(-1.5f, 1.5f)

          sumFlowX += vx
          sumFlowY += vy

          // Radial divergence: flow pointing outward from center => camera moving FORWARD (+Z)
          val rx = (gx - cx) / cx
          val ry = (gy - cy) / cy
          val rNormSq = rx * rx + ry * ry
          if (rNormSq > 0.12f) {
            sumDivergence += (vx * rx + vy * ry) / sqrt(rNormSq)
          }
          validCells++
        }
      }
    }

    System.arraycopy(currGrid, 0, prevGrid, 0, currGrid.size)

    if (validCells < 18) {
      decayVelocities()
      statusLabel = "LOW TEXTURE"
      return
    }

    val invCells = 1f / validCells
    val meanFlowX = sumFlowX * invCells
    val meanFlowY = sumFlowY * invCells
    val meanDiv = sumDivergence * invCells

    // Subtract expected optical flow caused purely by phone rotation (gyroscope compensation)
    val focalGrid = GRID_W * 0.85f
    val rotFlowX = -gyroYRadSec * safeDt * focalGrid
    val rotFlowY = gyroXRadSec * safeDt * focalGrid
    val transFlowX = meanFlowX - rotFlowX
    val transFlowY = meanFlowY - rotFlowY

    val gyroMag = sqrt(gyroXRadSec * gyroXRadSec + gyroYRadSec * gyroYRadSec)
    val flowMag = sqrt(transFlowX * transFlowX + transFlowY * transFlowY) + abs(meanDiv) * 1.4f

    // --- Tiny Neural Stationary/Motion Gate (4 -> 1 sigmoid classifier) ---
    // Separates real physical walking/translation from standing-still hand tremor or pure spinning.
    val z =
      (2.4f * linearAccelMag) +
        (4.2f * flowMag) -
        (1.9f * gyroMag) +
        (0.015f * max(0, validCells - 30)) -
        2.35f
    val moveProb = (1.0 / (1.0 + exp(-z.toDouble()))).toFloat()
    motionConfidence = moveProb

    if (moveProb < 0.42f) {
      decayVelocities()
      statusLabel = "WORLD LOCKED"
      return
    }

    // Convert optical flow + radial expansion into metric velocity (m/s)
    // On front camera, radial expansion means moving closer to camera / backward relative to rear view
    val dirSign = if (isFrontCamera) -1f else 1f
    val estVz = (meanDiv / safeDt * 0.24f * dirSign).coerceIn(-1.4f, 1.4f)
    val estVx = (-transFlowX / safeDt * 0.14f).coerceIn(-1.1f, 1.1f)
    val estVy = (transFlowY / safeDt * 0.10f).coerceIn(-0.8f, 0.8f)

    val blend = 0.35f * moveProb
    localVelX += (estVx - localVelX) * blend
    localVelY += (estVy - localVelY) * blend
    localVelZ += (estVz - localVelZ) * blend

    statusLabel =
      when {
        localVelZ > 0.12f -> "MOVING CLOSER"
        localVelZ < -0.12f -> "MOVING BACK"
        abs(localVelX) > 0.12f -> "STRAFING 3D"
        else -> "6DoF TRACKING"
      }
  }

  private fun decayVelocities() {
    localVelX *= 0.65f
    localVelY *= 0.65f
    localVelZ *= 0.65f
    if (abs(localVelX) < 0.01f) localVelX = 0f
    if (abs(localVelY) < 0.01f) localVelY = 0f
    if (abs(localVelZ) < 0.01f) localVelZ = 0f
  }

  private companion object {
    const val GRID_W = 24
    const val GRID_H = 18
  }
}
