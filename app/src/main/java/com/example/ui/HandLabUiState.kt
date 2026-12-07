package com.example.ui

import com.example.ai.AiHandClass
import com.example.gesture.GestureState
import com.example.gesture.HandPose
import com.example.gesture.MutableGestureSnapshot
import com.example.spatial.ProjectedWindowTransform
import com.example.spatial.SpatialRoom
import com.example.spatial.SpatialWindowState
import com.example.tracking.CursorPredictor
import com.example.tracking.DelegateMode
import com.example.tracking.ModelStatus
import com.example.tracking.MutableTrackingFrame
import com.example.tracking.TrackingConfig

data class TelemetrySnapshot(
  val cameraFps: Float = 0f,
  val trackingFps: Float = 0f,
  val renderFps: Float = 0f,
  val latencyMs: Float = 0f,
  val gestureState: GestureState = GestureState.IDLE,
  val primaryPose: HandPose = HandPose.NONE,
  val secondaryPose: HandPose = HandPose.NONE,
  val aiHandClass: AiHandClass = AiHandClass.NEUTRAL,
  val aiConfidence: Float = 0f,
  val vioStatus: String = "WORLD LOCKED",
  val pinchRatio: Float = 1f,
  val handConfidence: Float = 0f,
  val handCount: Int = 0,
  val isDoublePinchScrolling: Boolean = false,
  val isTwoHandPinching: Boolean = false,
  val twoHandDistancePx: Float = 0f,
)

data class HandLabUiState(
  val config: TrackingConfig = TrackingConfig(),
  val useFrontCamera: Boolean = true,
  val isDockOpen: Boolean = false,
  val rooms: List<SpatialRoom> =
    listOf(
      SpatialRoom(id = "room_1", name = "Living Room"),
      SpatialRoom(id = "room_2", name = "Studio"),
    ),
  val activeRoomId: String = "room_1",
  val windows: List<SpatialWindowState> = emptyList(),
  val projectedTransforms: Map<String, ProjectedWindowTransform> = emptyMap(),
  val focusedWindowId: String? = null,
  val draggingWindowId: String? = null,
  val hoveredTargetId: String? = null,
  val camX: Float = 0f,
  val camY: Float = 0f,
  val camZ: Float = 0f,
  val cameraYawDeg: Float = 0f,
  val cameraPitchDeg: Float = 0f,
  val isOrientationSensorAvailable: Boolean = true,
  val modelStatus: ModelStatus = ModelStatus.LOADING,
  val delegateMode: DelegateMode = DelegateMode.UNAVAILABLE,
  val statusMessage: String? = null,
  val cameraError: String? = null,
  val telemetry: TelemetrySnapshot = TelemetrySnapshot(),
  val lastEventSummary: String = "Hold Open Hand 5s for Apps · Pinch = Click · Double-Pinch = Scroll",
)

class MutableTestSquareState {
  var centerX: Float = 0f
  var centerY: Float = 0f
  var halfSizePx: Float = 96f
  var initialized: Boolean = false
  var isHovered: Boolean = false
  var isGrabbed: Boolean = false
  var grabOffsetX: Float = 0f
  var grabOffsetY: Float = 0f

  fun ensureInitialized(viewWidth: Float, viewHeight: Float, halfSize: Float) {
    halfSizePx = halfSize
    if (!initialized && viewWidth > 0f && viewHeight > 0f) {
      centerX = viewWidth * 0.5f
      centerY = viewHeight * 0.52f
      initialized = true
    } else if (initialized && viewWidth > 0f && viewHeight > 0f) {
      centerX = centerX.coerceIn(halfSizePx, (viewWidth - halfSizePx).coerceAtLeast(halfSizePx))
      centerY = centerY.coerceIn(halfSizePx, (viewHeight - halfSizePx).coerceAtLeast(halfSizePx))
    }
  }

  fun resetToCenter(viewWidth: Float, viewHeight: Float) {
    if (viewWidth > 0f && viewHeight > 0f) {
      centerX = viewWidth * 0.5f
      centerY = viewHeight * 0.52f
      isGrabbed = false
      isHovered = false
      initialized = true
    }
  }

  fun containsPoint(px: Float, py: Float, hitSlopPx: Float = 20f): Boolean {
    val extent = halfSizePx + hitSlopPx
    return px >= centerX - extent &&
      px <= centerX + extent &&
      py >= centerY - extent &&
      py <= centerY + extent
  }

  fun updateWithCursor(
    cursorX: Float,
    cursorY: Float,
    cursorVisible: Boolean,
    gestureState: GestureState,
    viewWidth: Float,
    viewHeight: Float,
  ) {
    if (!initialized || viewWidth <= 0f || viewHeight <= 0f) return

    val pinchingOrDragging = gestureState == GestureState.PINCH || gestureState == GestureState.DRAG
    val inside = cursorVisible && containsPoint(cursorX, cursorY)
    isHovered = inside

    if (!isGrabbed) {
      if (pinchingOrDragging && inside) {
        isGrabbed = true
        grabOffsetX = cursorX - centerX
        grabOffsetY = cursorY - centerY
      }
    } else {
      if (!pinchingOrDragging || !cursorVisible) {
        isGrabbed = false
      } else {
        val margin = halfSizePx + 8f
        centerX = (cursorX - grabOffsetX).coerceIn(margin, (viewWidth - margin).coerceAtLeast(margin))
        centerY = (cursorY - grabOffsetY).coerceIn(margin, (viewHeight - margin).coerceAtLeast(margin))
      }
    }
  }
}

class RenderLoopState(
  val frame: MutableTrackingFrame = MutableTrackingFrame(),
  val cursor: CursorPredictor = CursorPredictor(),
  val square: MutableTestSquareState = MutableTestSquareState(),
  var gestureSnapshot: MutableGestureSnapshot = MutableGestureSnapshot(),
  var showLandmarks: Boolean = true,
  var filterEnabled: Boolean = true,
  var showCalibrationBox: Boolean = false,
  var openPalmHoldProgress: Float = 0f,
  var openPalmSecondsRemaining: Int = 5,
  var offscreenLeftCount: Int = 0,
  var offscreenRightCount: Int = 0,
)
