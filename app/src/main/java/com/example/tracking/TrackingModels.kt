package com.example.tracking

import kotlin.math.max

const val HAND_LANDMARK_COUNT = 21
const val MAX_HANDS = 2

object HandLandmarkIndex {
  const val WRIST = 0
  const val THUMB_CMC = 1
  const val THUMB_MCP = 2
  const val THUMB_IP = 3
  const val THUMB_TIP = 4
  const val INDEX_MCP = 5
  const val INDEX_PIP = 6
  const val INDEX_DIP = 7
  const val INDEX_TIP = 8
  const val MIDDLE_MCP = 9
  const val MIDDLE_PIP = 10
  const val MIDDLE_DIP = 11
  const val MIDDLE_TIP = 12
  const val RING_MCP = 13
  const val RING_PIP = 14
  const val RING_DIP = 15
  const val RING_TIP = 16
  const val PINKY_MCP = 17
  const val PINKY_PIP = 18
  const val PINKY_DIP = 19
  const val PINKY_TIP = 20
}

/**
 * Flat pairs [start0, end0, start1, end1, ...] of all 21 MediaPipe hand skeleton connections.
 * Iterated by index step 2 in the render loop with zero heap allocations.
 */
val HAND_BONE_CONNECTIONS: IntArray =
  intArrayOf(
    // Thumb
    0, 1, 1, 2, 2, 3, 3, 4,
    // Index finger
    0, 5, 5, 6, 6, 7, 7, 8,
    // Middle finger
    5, 9, 9, 10, 10, 11, 11, 12,
    // Ring finger
    9, 13, 13, 14, 14, 15, 15, 16,
    // Pinky finger
    13, 17, 0, 17, 17, 18, 18, 19, 19, 20,
  )

enum class DelegateMode(val displayLabel: String) {
  GPU("GPU"),
  CPU("CPU"),
  UNAVAILABLE("OFF"),
}

enum class ModelStatus {
  LOADING,
  READY,
  MISSING_ASSET,
  ERROR,
}

data class TrackingConfig(
  val minCutoff: Float = 1.2f,
  val beta: Float = 0.08f,
  val pinchStartThreshold: Float = 0.36f,
  val pinchReleaseThreshold: Float = 0.50f,
  val predictionStrength: Float = 0.45f,
  val minDetectionConfidence: Float = 0.55f,
  val minTrackingConfidence: Float = 0.55f,
  val trackingFpsCap: Int = 30,
  val filterEnabled: Boolean = true,
  val showLandmarks: Boolean = true,
  val glassStyle: com.example.spatial.GlassStyle = com.example.spatial.GlassStyle.LIQUID_GLASS,
  val glassOpacity: Float = 0.72f,
  val spatial3dEnabled: Boolean = true,
  val antiDipEnabled: Boolean = true,
  val ergonomicZoneEnabled: Boolean = true,
  val spatialSoundEnabled: Boolean = true,
  val showCalibrationBox: Boolean = false,
  val desktopModeEnabled: Boolean = true,
  val aiHandAssistEnabled: Boolean = true,
)

/**
 * Pre-allocated mutable storage for one detected hand.
 * Reused across frames to guarantee zero per-frame garbage generation.
 */
class MutableHandData {
  var present: Boolean = false
  var isRightHand: Boolean = true
  var label: String = "Right"
  var confidence: Float = 0f

  // Flat [x0, y0, z0, x1, y1, z1, ...] normalized [0..1] in oriented camera space.
  val rawNormalized: FloatArray = FloatArray(HAND_LANDMARK_COUNT * 3)
  val filteredNormalized: FloatArray = FloatArray(HAND_LANDMARK_COUNT * 3)
  val activeNormalized: FloatArray = FloatArray(HAND_LANDMARK_COUNT * 3)

  // Flat [x0, y0, x1, y1, ...] mapped to Compose overlay pixel space.
  val screenXY: FloatArray = FloatArray(HAND_LANDMARK_COUNT * 2)

  fun clear() {
    present = false
    confidence = 0f
  }

  fun copyFrom(other: MutableHandData) {
    present = other.present
    isRightHand = other.isRightHand
    label = other.label
    confidence = other.confidence
    if (present) {
      System.arraycopy(other.rawNormalized, 0, rawNormalized, 0, rawNormalized.size)
      System.arraycopy(other.filteredNormalized, 0, filteredNormalized, 0, filteredNormalized.size)
      System.arraycopy(other.activeNormalized, 0, activeNormalized, 0, activeNormalized.size)
      System.arraycopy(other.screenXY, 0, screenXY, 0, screenXY.size)
    }
  }
}

/**
 * Pre-allocated container representing one complete tracking update for up to [MAX_HANDS] hands.
 */
class MutableTrackingFrame {
  val hands: Array<MutableHandData> = Array(MAX_HANDS) { MutableHandData() }
  var handCount: Int = 0
  var primaryHandSlot: Int = -1
  var imageWidth: Int = 0
  var imageHeight: Int = 0
  var captureTimestampMs: Long = 0L
  var resultTimestampMs: Long = 0L
  var latencyMs: Float = 0f
  var sequenceId: Long = 0L

  fun clear() {
    handCount = 0
    primaryHandSlot = -1
    for (i in 0 until MAX_HANDS) {
      hands[i].clear()
    }
  }

  fun copyFrom(other: MutableTrackingFrame) {
    handCount = other.handCount
    primaryHandSlot = other.primaryHandSlot
    imageWidth = other.imageWidth
    imageHeight = other.imageHeight
    captureTimestampMs = other.captureTimestampMs
    resultTimestampMs = other.resultTimestampMs
    latencyMs = other.latencyMs
    sequenceId = other.sequenceId
    for (i in 0 until MAX_HANDS) {
      hands[i].copyFrom(other.hands[i])
    }
  }
}

/**
 * Allocation-free rolling-window FPS counter backed by a fixed circular timestamp array.
 */
class RollingFpsCounter(windowSize: Int = 30) {
  private val timestampsNs = LongArray(max(2, windowSize))
  private var head = 0
  private var count = 0
  @Volatile var currentFps: Float = 0f
    private set

  fun recordFrame(timestampNs: Long): Float {
    timestampsNs[head] = timestampNs
    head = (head + 1) % timestampsNs.size
    if (count < timestampsNs.size) {
      count++
    }
    if (count < 2) {
      currentFps = 0f
      return 0f
    }
    val oldestIndex = (head - count + timestampsNs.size) % timestampsNs.size
    val newestIndex = (head - 1 + timestampsNs.size) % timestampsNs.size
    val spanNs = timestampsNs[newestIndex] - timestampsNs[oldestIndex]
    currentFps =
      if (spanNs > 0L) {
        ((count - 1) * 1_000_000_000.0 / spanNs).toFloat()
      } else {
        0f
      }
    return currentFps
  }

  fun decayIfStale(nowNs: Long, staleThresholdNs: Long = 750_000_000L): Float {
    if (count == 0) {
      currentFps = 0f
      return 0f
    }
    val newestIndex = (head - 1 + timestampsNs.size) % timestampsNs.size
    if (nowNs - timestampsNs[newestIndex] > staleThresholdNs) {
      currentFps = 0f
    }
    return currentFps
  }

  fun reset() {
    head = 0
    count = 0
    currentFps = 0f
  }
}
