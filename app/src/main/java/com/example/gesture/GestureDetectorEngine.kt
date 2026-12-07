package com.example.gesture

import com.example.tracking.HandLandmarkIndex
import com.example.tracking.MAX_HANDS
import com.example.tracking.MutableHandData
import com.example.tracking.MutableTrackingFrame
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Hand gesture detector & finite state machine:
 *   IDLE -> HOVER -> PINCH -> DRAG -> RELEASE
 *
 * Features:
 * - Scale-invariant pinch ratio = dist(thumb_tip 4, index_tip 8) / dist(wrist 0, middle_mcp 9),
 *   aspect-corrected by image width & height so it behaves identically at any distance or angle.
 * - Separate start-pinch and release-pinch hysteresis thresholds + short temporal debounce.
 * - Open palm, fist, and simultaneous two-hand pinch distance detection.
 * - Exposes [events] as a non-blocking Kotlin [SharedFlow] while mutating [snapshot] with zero
 *   allocations on steady-state frames.
 */
class GestureDetectorEngine {
  private val _events =
    MutableSharedFlow<GestureEvent>(
      replay = 0,
      extraBufferCapacity = 32,
      onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
  val events: SharedFlow<GestureEvent> = _events.asSharedFlow()

  val snapshot = MutableGestureSnapshot()

  // Per-hand pinch hysteresis + debounce state
  private val handPinching = BooleanArray(MAX_HANDS)
  private val handPinchCandidateSinceMs = LongArray(MAX_HANDS) { -1L }
  private val handReleaseCandidateSinceMs = LongArray(MAX_HANDS) { -1L }
  private val handPinchRatios = FloatArray(MAX_HANDS) { 1f }
  private val handPoses = Array(MAX_HANDS) { HandPose.NONE }
  private val lastEmittedPose = Array(MAX_HANDS) { HandPose.NONE }

  // Primary state machine tracking
  private var currentState = GestureState.IDLE
  private var pinchAnchorX = 0f
  private var pinchAnchorY = 0f
  private var lastDragX = 0f
  private var lastDragY = 0f
  private var releaseStateUntilMs = 0L
  private var lastHandPresentMs = 0L
  private var wasTwoHandPinching = false

  fun reset() {
    snapshot.reset()
    for (i in 0 until MAX_HANDS) {
      handPinching[i] = false
      handPinchCandidateSinceMs[i] = -1L
      handReleaseCandidateSinceMs[i] = -1L
      handPinchRatios[i] = 1f
      handPoses[i] = HandPose.NONE
      lastEmittedPose[i] = HandPose.NONE
    }
    currentState = GestureState.IDLE
    pinchAnchorX = 0f
    pinchAnchorY = 0f
    lastDragX = 0f
    lastDragY = 0f
    releaseStateUntilMs = 0L
    lastHandPresentMs = 0L
    wasTwoHandPinching = false
  }

  /**
   * Evaluates gestures for the latest tracked frame and current cursor pixel coordinates.
   * Safe to invoke at tracking rate or display refresh rate.
   */
  fun process(
    frame: MutableTrackingFrame,
    cursorScreenX: Float,
    cursorScreenY: Float,
    pinchStartThreshold: Float,
    pinchReleaseThreshold: Float,
    nowMs: Long,
  ): MutableGestureSnapshot {
    val safeStart = pinchStartThreshold.coerceIn(0.10f, 0.85f)
    val safeRelease = max(pinchReleaseThreshold, safeStart + 0.04f).coerceAtMost(0.95f)
    val imgW = max(1, frame.imageWidth).toFloat()
    val imgH = max(1, frame.imageHeight).toFloat()

    // 1. Evaluate each hand slot independently
    for (slot in 0 until MAX_HANDS) {
      val hand = frame.hands[slot]
      if (!hand.present) {
        handPinchRatios[slot] = 1f
        // Hold pinch briefly during micro-dropout on primary hand, otherwise clear
        if (nowMs - lastHandPresentMs > DROPOUT_GRACE_MS || slot != frame.primaryHandSlot) {
          handPinching[slot] = false
          handPinchCandidateSinceMs[slot] = -1L
          handReleaseCandidateSinceMs[slot] = -1L
          handPoses[slot] = HandPose.NONE
        }
        continue
      }

      val ratio = computeNormalizedPinchRatio(hand.activeNormalized, imgW, imgH)
      handPinchRatios[slot] = ratio

      // Hysteresis + short debounce
      val isPinchingNow =
        updatePinchHysteresis(
          slot = slot,
          ratio = ratio,
          startThreshold = safeStart,
          releaseThreshold = safeRelease,
          nowMs = nowMs,
        )

      val pose =
        if (isPinchingNow) {
          HandPose.PINCH
        } else {
          classifyNonPinchPose(hand.activeNormalized, imgW, imgH)
        }
      handPoses[slot] = pose

      if (pose != lastEmittedPose[slot] && (pose == HandPose.OPEN_PALM || pose == HandPose.FIST)) {
        lastEmittedPose[slot] = pose
        _events.tryEmit(GestureEvent.PoseChanged(hand.label, pose, nowMs))
      } else if (pose != HandPose.OPEN_PALM && pose != HandPose.FIST) {
        lastEmittedPose[slot] = pose
      }
    }

    // 2. Determine primary and secondary hand slots
    val primarySlot = frame.primaryHandSlot
    val hasPrimary = primarySlot in 0 until MAX_HANDS && frame.hands[primarySlot].present

    if (hasPrimary) {
      lastHandPresentMs = nowMs
      val primaryHand = frame.hands[primarySlot]
      val primaryPinching = handPinching[primarySlot]
      snapshot.pinchRatio = handPinchRatios[primarySlot]
      snapshot.primaryPose = handPoses[primarySlot]
      snapshot.primaryHandConfidence = primaryHand.confidence
      snapshot.isPrimaryPinching = primaryPinching

      val secondarySlot = 1 - primarySlot
      if (frame.hands[secondarySlot].present) {
        snapshot.secondaryPose = handPoses[secondarySlot]
        snapshot.secondaryPinchRatio = handPinchRatios[secondarySlot]
        snapshot.isSecondaryPinching = handPinching[secondarySlot]
      } else {
        snapshot.secondaryPose = HandPose.NONE
        snapshot.secondaryPinchRatio = 1f
        snapshot.isSecondaryPinching = false
      }

      // 3. Advance primary finite state machine: IDLE -> HOVER -> PINCH -> DRAG -> RELEASE
      when (currentState) {
        GestureState.IDLE -> {
          currentState =
            if (primaryPinching) {
              enterPinch(cursorScreenX, cursorScreenY, snapshot.pinchRatio, nowMs)
            } else {
              GestureState.HOVER
            }
        }
        GestureState.HOVER -> {
          if (primaryPinching) {
            currentState = enterPinch(cursorScreenX, cursorScreenY, snapshot.pinchRatio, nowMs)
          }
        }
        GestureState.PINCH -> {
          if (!primaryPinching) {
            currentState = enterRelease(cursorScreenX, cursorScreenY, wasDragging = false, nowMs)
          } else {
            val disp = hypot(cursorScreenX - pinchAnchorX, cursorScreenY - pinchAnchorY)
            if (disp >= DRAG_START_DISTANCE_PX) {
              currentState = GestureState.DRAG
              val dx = cursorScreenX - lastDragX
              val dy = cursorScreenY - lastDragY
              lastDragX = cursorScreenX
              lastDragY = cursorScreenY
              _events.tryEmit(GestureEvent.DragMoved(cursorScreenX, cursorScreenY, dx, dy, nowMs))
            }
          }
        }
        GestureState.DRAG -> {
          if (!primaryPinching) {
            currentState = enterRelease(cursorScreenX, cursorScreenY, wasDragging = true, nowMs)
          } else {
            val dx = cursorScreenX - lastDragX
            val dy = cursorScreenY - lastDragY
            if (dx != 0f || dy != 0f) {
              lastDragX = cursorScreenX
              lastDragY = cursorScreenY
              _events.tryEmit(GestureEvent.DragMoved(cursorScreenX, cursorScreenY, dx, dy, nowMs))
            }
          }
        }
        GestureState.RELEASE -> {
          if (primaryPinching) {
            currentState = enterPinch(cursorScreenX, cursorScreenY, snapshot.pinchRatio, nowMs)
          } else if (nowMs >= releaseStateUntilMs) {
            currentState = GestureState.HOVER
          }
        }
      }
    } else {
      // No hand detected in this frame: honor short dropout hold before transitioning to IDLE
      val sinceLastHand = nowMs - lastHandPresentMs
      if (sinceLastHand > DROPOUT_GRACE_MS) {
        if (currentState == GestureState.PINCH || currentState == GestureState.DRAG) {
          val wasDragging = currentState == GestureState.DRAG
          currentState = enterRelease(cursorScreenX, cursorScreenY, wasDragging, nowMs)
        } else if (currentState == GestureState.RELEASE && nowMs >= releaseStateUntilMs) {
          currentState = GestureState.IDLE
        } else if (currentState != GestureState.RELEASE) {
          currentState = GestureState.IDLE
        }
        snapshot.primaryPose = HandPose.NONE
        snapshot.secondaryPose = HandPose.NONE
        snapshot.pinchRatio = 1f
        snapshot.secondaryPinchRatio = 1f
        snapshot.primaryHandConfidence = 0f
        snapshot.isPrimaryPinching = false
        snapshot.isSecondaryPinching = false
      }
    }

    // 4. Two-hand pinch detection & inter-hand distance
    val hand0 = frame.hands[0]
    val hand1 = frame.hands[1]
    val bothPinching = hand0.present && hand1.present && handPinching[0] && handPinching[1]
    snapshot.isTwoHandPinching = bothPinching

    if (bothPinching) {
      val h0x = midpointScreen(hand0, HandLandmarkIndex.THUMB_TIP, HandLandmarkIndex.INDEX_TIP, axis = 0)
      val h0y = midpointScreen(hand0, HandLandmarkIndex.THUMB_TIP, HandLandmarkIndex.INDEX_TIP, axis = 1)
      val h1x = midpointScreen(hand1, HandLandmarkIndex.THUMB_TIP, HandLandmarkIndex.INDEX_TIP, axis = 0)
      val h1y = midpointScreen(hand1, HandLandmarkIndex.THUMB_TIP, HandLandmarkIndex.INDEX_TIP, axis = 1)

      val distPx = hypot(h1x - h0x, h1y - h0y)
      val n0x = (hand0.activeNormalized[HandLandmarkIndex.THUMB_TIP * 3] + hand0.activeNormalized[HandLandmarkIndex.INDEX_TIP * 3]) * 0.5f
      val n0y = (hand0.activeNormalized[HandLandmarkIndex.THUMB_TIP * 3 + 1] + hand0.activeNormalized[HandLandmarkIndex.INDEX_TIP * 3 + 1]) * 0.5f
      val n1x = (hand1.activeNormalized[HandLandmarkIndex.THUMB_TIP * 3] + hand1.activeNormalized[HandLandmarkIndex.INDEX_TIP * 3]) * 0.5f
      val n1y = (hand1.activeNormalized[HandLandmarkIndex.THUMB_TIP * 3 + 1] + hand1.activeNormalized[HandLandmarkIndex.INDEX_TIP * 3 + 1]) * 0.5f
      val normDist = hypot(n1x - n0x, n1y - n0y)

      snapshot.hand0PinchX = h0x
      snapshot.hand0PinchY = h0y
      snapshot.hand1PinchX = h1x
      snapshot.hand1PinchY = h1y
      snapshot.twoHandDistancePx = distPx
      snapshot.twoHandNormalizedDistance = normDist
      wasTwoHandPinching = true

      _events.tryEmit(
        GestureEvent.TwoHandPinchUpdated(
          active = true,
          distancePx = distPx,
          normalizedDistance = normDist,
          midX = (h0x + h1x) * 0.5f,
          midY = (h0y + h1y) * 0.5f,
          timestampMs = nowMs,
        )
      )
    } else {
      snapshot.twoHandDistancePx = 0f
      snapshot.twoHandNormalizedDistance = 0f
      if (wasTwoHandPinching) {
        wasTwoHandPinching = false
        _events.tryEmit(
          GestureEvent.TwoHandPinchUpdated(
            active = false,
            distancePx = 0f,
            normalizedDistance = 0f,
            midX = 0f,
            midY = 0f,
            timestampMs = nowMs,
          )
        )
      }
    }

    snapshot.state = currentState
    return snapshot
  }

  private fun enterPinch(x: Float, y: Float, ratio: Float, nowMs: Long): GestureState {
    pinchAnchorX = x
    pinchAnchorY = y
    lastDragX = x
    lastDragY = y
    _events.tryEmit(GestureEvent.PinchStarted(x, y, ratio, nowMs))
    return GestureState.PINCH
  }

  private fun enterRelease(x: Float, y: Float, wasDragging: Boolean, nowMs: Long): GestureState {
    releaseStateUntilMs = nowMs + RELEASE_HOLD_MS
    _events.tryEmit(GestureEvent.PinchReleased(x, y, wasDragging, nowMs))
    return GestureState.RELEASE
  }

  private fun updatePinchHysteresis(
    slot: Int,
    ratio: Float,
    startThreshold: Float,
    releaseThreshold: Float,
    nowMs: Long,
  ): Boolean {
    val currentlyPinching = handPinching[slot]
    if (!currentlyPinching) {
      if (ratio <= startThreshold) {
        val since = handPinchCandidateSinceMs[slot]
        if (since < 0L) {
          handPinchCandidateSinceMs[slot] = nowMs
        } else if (nowMs - since >= PINCH_DEBOUNCE_MS) {
          handPinching[slot] = true
          handPinchCandidateSinceMs[slot] = -1L
          handReleaseCandidateSinceMs[slot] = -1L
        }
      } else {
        handPinchCandidateSinceMs[slot] = -1L
      }
    } else {
      if (ratio >= releaseThreshold) {
        val since = handReleaseCandidateSinceMs[slot]
        if (since < 0L) {
          handReleaseCandidateSinceMs[slot] = nowMs
        } else if (nowMs - since >= RELEASE_DEBOUNCE_MS) {
          handPinching[slot] = false
          handReleaseCandidateSinceMs[slot] = -1L
          handPinchCandidateSinceMs[slot] = -1L
        }
      } else {
        handReleaseCandidateSinceMs[slot] = -1L
      }
    }
    return handPinching[slot]
  }

  /**
   * Computes palm-size-normalized pinch ratio:
   *   distance(thumb tip 4, index tip 8) / distance(wrist 0, middle MCP 9)
   * using aspect-corrected 3D coordinates so distance and camera aspect ratio cancel out.
   */
  internal fun computeNormalizedPinchRatio(
    coords: FloatArray,
    imageWidth: Float,
    imageHeight: Float,
  ): Float {
    val palmSize =
      distance3D(
        coords = coords,
        a = HandLandmarkIndex.WRIST,
        b = HandLandmarkIndex.MIDDLE_MCP,
        scaleX = imageWidth,
        scaleY = imageHeight,
      )
    if (palmSize < 1e-4f) return 1f
    val pinchDist =
      distance3D(
        coords = coords,
        a = HandLandmarkIndex.THUMB_TIP,
        b = HandLandmarkIndex.INDEX_TIP,
        scaleX = imageWidth,
        scaleY = imageHeight,
      )
    return (pinchDist / palmSize).coerceIn(0f, 3f)
  }

  /**
   * Classifies open palm vs fist vs neutral pose from finger extension ratios relative to wrist/palm.
   */
  internal fun classifyNonPinchPose(
    coords: FloatArray,
    imageWidth: Float,
    imageHeight: Float,
  ): HandPose {
    val palmSize =
      distance3D(
        coords,
        HandLandmarkIndex.WRIST,
        HandLandmarkIndex.MIDDLE_MCP,
        imageWidth,
        imageHeight,
      )
    if (palmSize < 1e-4f) return HandPose.NEUTRAL

    val indexExt =
      isFingerExtended(
        coords,
        HandLandmarkIndex.INDEX_PIP,
        HandLandmarkIndex.INDEX_TIP,
        palmSize,
        imageWidth,
        imageHeight,
      )
    val middleExt =
      isFingerExtended(
        coords,
        HandLandmarkIndex.MIDDLE_PIP,
        HandLandmarkIndex.MIDDLE_TIP,
        palmSize,
        imageWidth,
        imageHeight,
      )
    val ringExt =
      isFingerExtended(
        coords,
        HandLandmarkIndex.RING_PIP,
        HandLandmarkIndex.RING_TIP,
        palmSize,
        imageWidth,
        imageHeight,
      )
    val pinkyExt =
      isFingerExtended(
        coords,
        HandLandmarkIndex.PINKY_PIP,
        HandLandmarkIndex.PINKY_TIP,
        palmSize,
        imageWidth,
        imageHeight,
      )

    val thumbToPinkyMcp =
      distance3D(
        coords,
        HandLandmarkIndex.THUMB_TIP,
        HandLandmarkIndex.PINKY_MCP,
        imageWidth,
        imageHeight,
      )
    val thumbExtended = thumbToPinkyMcp > palmSize * 0.92f

    if (indexExt && middleExt && ringExt && pinkyExt && thumbExtended) {
      return HandPose.OPEN_PALM
    }

    val indexCurled =
      isFingerCurled(
        coords,
        HandLandmarkIndex.INDEX_PIP,
        HandLandmarkIndex.INDEX_TIP,
        palmSize,
        imageWidth,
        imageHeight,
      )
    val middleCurled =
      isFingerCurled(
        coords,
        HandLandmarkIndex.MIDDLE_PIP,
        HandLandmarkIndex.MIDDLE_TIP,
        palmSize,
        imageWidth,
        imageHeight,
      )
    val ringCurled =
      isFingerCurled(
        coords,
        HandLandmarkIndex.RING_PIP,
        HandLandmarkIndex.RING_TIP,
        palmSize,
        imageWidth,
        imageHeight,
      )
    val pinkyCurled =
      isFingerCurled(
        coords,
        HandLandmarkIndex.PINKY_PIP,
        HandLandmarkIndex.PINKY_TIP,
        palmSize,
        imageWidth,
        imageHeight,
      )

    if (indexCurled && middleCurled && ringCurled && pinkyCurled) {
      return HandPose.FIST
    }

    return HandPose.NEUTRAL
  }

  private fun isFingerExtended(
    coords: FloatArray,
    pip: Int,
    tip: Int,
    palmSize: Float,
    scaleX: Float,
    scaleY: Float,
  ): Boolean {
    val wristToTip = distance3D(coords, HandLandmarkIndex.WRIST, tip, scaleX, scaleY)
    val wristToPip = distance3D(coords, HandLandmarkIndex.WRIST, pip, scaleX, scaleY)
    return wristToTip > wristToPip * 1.15f && wristToTip > palmSize * 1.25f
  }

  private fun isFingerCurled(
    coords: FloatArray,
    pip: Int,
    tip: Int,
    palmSize: Float,
    scaleX: Float,
    scaleY: Float,
  ): Boolean {
    val wristToTip = distance3D(coords, HandLandmarkIndex.WRIST, tip, scaleX, scaleY)
    val wristToPip = distance3D(coords, HandLandmarkIndex.WRIST, pip, scaleX, scaleY)
    return wristToTip < wristToPip * 1.05f && wristToTip < palmSize * 1.22f
  }

  private fun distance3D(
    coords: FloatArray,
    a: Int,
    b: Int,
    scaleX: Float,
    scaleY: Float,
  ): Float {
    val baseA = a * 3
    val baseB = b * 3
    val dx = (coords[baseA] - coords[baseB]) * scaleX
    val dy = (coords[baseA + 1] - coords[baseB + 1]) * scaleY
    val dz = (coords[baseA + 2] - coords[baseB + 2]) * scaleX
    return sqrt(dx * dx + dy * dy + dz * dz)
  }

  private fun midpointScreen(hand: MutableHandData, a: Int, b: Int, axis: Int): Float {
    return (hand.screenXY[a * 2 + axis] + hand.screenXY[b * 2 + axis]) * 0.5f
  }

  companion object {
    const val PINCH_DEBOUNCE_MS = 35L
    const val RELEASE_DEBOUNCE_MS = 40L
    const val RELEASE_HOLD_MS = 85L
    const val DROPOUT_GRACE_MS = 160L
    const val DRAG_START_DISTANCE_PX = 14f
  }
}
