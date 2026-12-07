package com.example.gesture

enum class GestureState {
  IDLE,
  HOVER,
  PINCH,
  DRAG,
  RELEASE,
}

enum class HandPose(val displayLabel: String) {
  NONE("NONE"),
  NEUTRAL("TRACKING"),
  PINCH("PINCH"),
  OPEN_PALM("OPEN PALM"),
  FIST("FIST"),
}

sealed interface GestureEvent {
  val timestampMs: Long

  data class PinchStarted(
    val x: Float,
    val y: Float,
    val pinchRatio: Float,
    override val timestampMs: Long,
  ) : GestureEvent

  data class DragMoved(
    val x: Float,
    val y: Float,
    val deltaX: Float,
    val deltaY: Float,
    override val timestampMs: Long,
  ) : GestureEvent

  data class PinchReleased(
    val x: Float,
    val y: Float,
    val wasDragging: Boolean,
    override val timestampMs: Long,
  ) : GestureEvent

  data class PoseChanged(
    val handLabel: String,
    val pose: HandPose,
    override val timestampMs: Long,
  ) : GestureEvent

  data class TwoHandPinchUpdated(
    val active: Boolean,
    val distancePx: Float,
    val normalizedDistance: Float,
    val midX: Float,
    val midY: Float,
    override val timestampMs: Long,
  ) : GestureEvent
}

/**
 * Reusable zero-allocation snapshot of current gesture detection output.
 */
class MutableGestureSnapshot {
  var state: GestureState = GestureState.IDLE
  var primaryPose: HandPose = HandPose.NONE
  var secondaryPose: HandPose = HandPose.NONE
  var pinchRatio: Float = 1f
  var secondaryPinchRatio: Float = 1f
  var primaryHandConfidence: Float = 0f
  var isPrimaryPinching: Boolean = false
  var isSecondaryPinching: Boolean = false
  var isTwoHandPinching: Boolean = false
  var twoHandDistancePx: Float = 0f
  var twoHandNormalizedDistance: Float = 0f
  var hand0PinchX: Float = 0f
  var hand0PinchY: Float = 0f
  var hand1PinchX: Float = 0f
  var hand1PinchY: Float = 0f

  fun reset() {
    state = GestureState.IDLE
    primaryPose = HandPose.NONE
    secondaryPose = HandPose.NONE
    pinchRatio = 1f
    secondaryPinchRatio = 1f
    primaryHandConfidence = 0f
    isPrimaryPinching = false
    isSecondaryPinching = false
    isTwoHandPinching = false
    twoHandDistancePx = 0f
    twoHandNormalizedDistance = 0f
    hand0PinchX = 0f
    hand0PinchY = 0f
    hand1PinchX = 0f
    hand1PinchY = 0f
  }
}
