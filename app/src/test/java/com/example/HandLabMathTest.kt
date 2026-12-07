package com.example

import com.example.gesture.GestureDetectorEngine
import com.example.gesture.GestureState
import com.example.gesture.HandPose
import com.example.tracking.CoordinateMapper
import com.example.tracking.CursorPredictor
import com.example.tracking.HandLandmarkIndex
import com.example.tracking.MutableTrackingFrame
import com.example.tracking.OneEuroFilter
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HandLabMathTest {

  @Test
  fun oneEuroFilter_suppressesStationaryJitterAndTracksFastMotion() {
    val filter = OneEuroFilter(minCutoff = 1.0f, beta = 0.1f)
    var t = 0.0
    var maxDeviation = 0f
    // Feed high-frequency +-0.02 jitter around 0.50
    for (i in 0 until 60) {
      val raw = 0.50f + if (i % 2 == 0) 0.02f else -0.02f
      val out = filter.filter(raw, t)
      if (i > 10) {
        maxDeviation = maxOf(maxDeviation, abs(out - 0.50f))
      }
      t += 1.0 / 30.0
    }
    assertTrue("Expected jitter attenuation below raw amplitude 0.02, got $maxDeviation", maxDeviation < 0.012f)

    // Fast step jump should converge rapidly with beta > 0
    var out = 0.50f
    for (i in 0 until 15) {
      out = filter.filter(0.90f, t)
      t += 1.0 / 30.0
    }
    assertTrue("Expected fast step response > 0.80, got $out", out > 0.80f)
  }

  @Test
  fun coordinateMapper_fillCenterCropAndCenterAlignment() {
    // 720x1280 portrait image mapped to 1080x2400 tall viewport (scale = 1.875, scaledW = 1350, offsetX = -135)
    val centerX = CoordinateMapper.mapX(0.5f, 720, 1280, 1080f, 2400f)
    val centerY = CoordinateMapper.mapY(0.5f, 720, 1280, 1080f, 2400f)
    val leftEdgeX = CoordinateMapper.mapX(0.0f, 720, 1280, 1080f, 2400f)
    val bottomEdgeY = CoordinateMapper.mapY(1.0f, 720, 1280, 1080f, 2400f)

    assertEquals(540f, centerX, 0.01f)
    assertEquals(1200f, centerY, 0.01f)
    assertEquals(-135f, leftEdgeX, 0.01f)
    assertEquals(2400f, bottomEdgeY, 0.01f)
  }

  @Test
  fun cursorPredictor_holdsDuringBriefDropoutAndEasesOut() {
    val predictor = CursorPredictor()
    var nowNs = 1_000_000_000L

    // Track hand at (400, 600)
    predictor.step(
      frameTimeNanos = nowNs,
      dtSec = 1f / 60f,
      hasHand = true,
      trackedScreenX = 400f,
      trackedScreenY = 600f,
      trackingSequenceId = 1L,
      predictionStrength = 0.5f,
      isPinching = false,
      viewWidth = 1080f,
      viewHeight = 2400f,
    )
    assertTrue(predictor.isVisible)

    // Drop tracking for 80ms (inside hold window) -> should stay visible near (400, 600)
    for (i in 0 until 5) {
      nowNs += 16_666_667L
      predictor.step(
        frameTimeNanos = nowNs,
        dtSec = 1f / 60f,
        hasHand = false,
        trackedScreenX = 0f,
        trackedScreenY = 0f,
        trackingSequenceId = 1L,
        predictionStrength = 0.5f,
        isPinching = false,
        viewWidth = 1080f,
        viewHeight = 2400f,
      )
    }
    assertTrue("Cursor should hold during brief dropout", predictor.isVisible && predictor.isHoldingDropout)
    assertEquals(400f, predictor.x, 2f)

    // Continue dropout past hold + ease-out (~450ms total) -> should ease out cleanly to hidden
    for (i in 0 until 30) {
      nowNs += 16_666_667L
      predictor.step(
        frameTimeNanos = nowNs,
        dtSec = 1f / 60f,
        hasHand = false,
        trackedScreenX = 0f,
        trackedScreenY = 0f,
        trackingSequenceId = 1L,
        predictionStrength = 0.5f,
        isPinching = false,
        viewWidth = 1080f,
        viewHeight = 2400f,
      )
    }
    assertFalse("Cursor should ease out completely after prolonged dropout", predictor.isVisible)
    assertEquals(0f, predictor.visibilityAlpha, 0.001f)
  }

  @Test
  fun gestureStateMachine_pinchHysteresisDragAndReleaseFlow() {
    val detector = GestureDetectorEngine()
    val frame = buildSyntheticHandFrame(thumbIndexGap = 0.12f) // wide open (ratio = 0.60)

    // 1. Hover state
    var snap = detector.process(frame, 300f, 400f, 0.36f, 0.50f, nowMs = 100L)
    assertEquals(GestureState.HOVER, snap.state)

    // 2. Enter pinch (ratio = 0.25 <= 0.36) -> debounce requires >= 35ms
    setThumbIndexGap(frame, 0.05f)
    snap = detector.process(frame, 300f, 400f, 0.36f, 0.50f, nowMs = 120L)
    assertEquals(GestureState.HOVER, snap.state)
    snap = detector.process(frame, 300f, 400f, 0.36f, 0.50f, nowMs = 165L)
    assertEquals(GestureState.PINCH, snap.state)

    // 3. Hysteresis band (ratio = 0.42 between 0.36 and 0.50) must stay pinched!
    setThumbIndexGap(frame, 0.084f)
    snap = detector.process(frame, 302f, 402f, 0.36f, 0.50f, nowMs = 220L)
    assertEquals(GestureState.PINCH, snap.state)

    // 4. Move past drag threshold (14px) -> transitions to DRAG
    snap = detector.process(frame, 340f, 400f, 0.36f, 0.50f, nowMs = 250L)
    assertEquals(GestureState.DRAG, snap.state)

    // 5. Open fingers above release threshold (ratio = 0.65 >= 0.50) + debounce -> RELEASE -> HOVER
    setThumbIndexGap(frame, 0.13f)
    detector.process(frame, 340f, 400f, 0.36f, 0.50f, nowMs = 280L)
    snap = detector.process(frame, 340f, 400f, 0.36f, 0.50f, nowMs = 330L)
    assertEquals(GestureState.RELEASE, snap.state)
    snap = detector.process(frame, 340f, 400f, 0.36f, 0.50f, nowMs = 450L)
    assertEquals(GestureState.HOVER, snap.state)
  }

  @Test
  fun gestureDetector_detectsOpenPalmAndFist() {
    val detector = GestureDetectorEngine()
    val openFrame = buildOpenPalmFrame()
    val openPose = detector.classifyNonPinchPose(openFrame.hands[0].activeNormalized, 1000f, 1000f)
    assertEquals(HandPose.OPEN_PALM, openPose)

    val fistFrame = buildFistFrame()
    val fistPose = detector.classifyNonPinchPose(fistFrame.hands[0].activeNormalized, 1000f, 1000f)
    assertEquals(HandPose.FIST, fistPose)
  }

  @Test
  fun spatialProjection_anchorsWindowIn3dSpaceAndCullsBehind() {
    val win =
      com.example.spatial.SpatialWindowState(
        id = "yt",
        appType = com.example.spatial.SpatialAppType.YOUTUBE,
        title = "YouTube",
        roomId = "room_1",
        anchorYawDeg = 0f,
        anchorPitchDeg = 0f,
      )

    // Looking straight ahead -> centered with zero 3D tilt
    val front =
      com.example.spatial.SpatialProjectionMath.projectWindow(
        window = win,
        cameraYawDeg = 0f,
        cameraPitchDeg = 0f,
        spatial3dEnabled = true,
        viewWidthPx = 1080f,
        viewHeightPx = 2400f,
        density = 2.75f,
      )
    assertTrue(front.isVisibleInFront)
    assertEquals(540f, front.centerX, 0.5f)
    assertEquals(0f, front.rotationYDeg, 0.1f)

    // Turning 20 degrees right -> window shifts left and tilts in 3D perspective
    val turned =
      com.example.spatial.SpatialProjectionMath.projectWindow(
        window = win,
        cameraYawDeg = 20f,
        cameraPitchDeg = 0f,
        spatial3dEnabled = true,
        viewWidthPx = 1080f,
        viewHeightPx = 2400f,
        density = 2.75f,
      )
    assertTrue(turned.isVisibleInFront)
    assertTrue("Expected window to shift left of center, got ${turned.centerX}", turned.centerX < 400f)
    assertTrue("Expected positive 3D rotationY tilt, got ${turned.rotationYDeg}", turned.rotationYDeg > 5f)

    // Turning 110 degrees away (another wall/room) -> culled from front frustum
    val behind =
      com.example.spatial.SpatialProjectionMath.projectWindow(
        window = win,
        cameraYawDeg = 110f,
        cameraPitchDeg = 0f,
        spatial3dEnabled = true,
        viewWidthPx = 1080f,
        viewHeightPx = 2400f,
        density = 2.75f,
      )
    assertFalse(behind.isVisibleInFront)
  }

  @Test
  fun cursorPredictor_antiDipAimLockReturnsPreDipPosition() {
    val predictor = CursorPredictor()
    var nowNs = 1_000_000_000L
    // Aim steady at (500, 400) for 6 frames (~100ms)
    for (i in 1..6) {
      nowNs += 16_666_667L
      predictor.step(
        frameTimeNanos = nowNs,
        dtSec = 1f / 60f,
        hasHand = true,
        trackedScreenX = 500f,
        trackedScreenY = 400f,
        trackingSequenceId = i.toLong(),
        predictionStrength = 0f,
        isPinching = false,
        viewWidth = 1080f,
        viewHeight = 2400f,
      )
    }
    // Sudden 35px downward finger dip on the final pinch frame
    nowNs += 16_666_667L
    predictor.step(
      frameTimeNanos = nowNs,
      dtSec = 1f / 60f,
      hasHand = true,
      trackedScreenX = 500f,
      trackedScreenY = 435f,
      trackingSequenceId = 7L,
      predictionStrength = 0f,
      isPinching = true,
      viewWidth = 1080f,
      viewHeight = 2400f,
    )
    val anchor = FloatArray(2)
    predictor.sampleAimAnchor(nowNs, lookbackMs = 65L, outXY = anchor)
    assertEquals(400f, anchor[1], 3f)
  }

  private fun buildSyntheticHandFrame(thumbIndexGap: Float): MutableTrackingFrame {
    val frame = MutableTrackingFrame()
    frame.imageWidth = 1000
    frame.imageHeight = 1000
    frame.handCount = 1
    frame.primaryHandSlot = 0
    val hand = frame.hands[0]
    hand.present = true
    hand.isRightHand = true
    hand.label = "Right"
    hand.confidence = 0.95f
    // Wrist (0) at (0.5, 0.8), Middle MCP (9) at (0.5, 0.6) -> palmSize = 0.20
    setLm(hand.activeNormalized, HandLandmarkIndex.WRIST, 0.5f, 0.8f)
    setLm(hand.activeNormalized, HandLandmarkIndex.MIDDLE_MCP, 0.5f, 0.6f)
    setThumbIndexGap(frame, thumbIndexGap)
    return frame
  }

  private fun setThumbIndexGap(frame: MutableTrackingFrame, gap: Float) {
    val arr = frame.hands[0].activeNormalized
    setLm(arr, HandLandmarkIndex.THUMB_TIP, 0.45f, 0.5f)
    setLm(arr, HandLandmarkIndex.INDEX_TIP, 0.45f + gap, 0.5f)
  }

  private fun buildOpenPalmFrame(): MutableTrackingFrame {
    val frame = buildSyntheticHandFrame(0.22f)
    val arr = frame.hands[0].activeNormalized
    setLm(arr, HandLandmarkIndex.WRIST, 0.50f, 0.80f)
    setLm(arr, HandLandmarkIndex.THUMB_TIP, 0.25f, 0.58f)
    setLm(arr, HandLandmarkIndex.INDEX_PIP, 0.40f, 0.56f)
    setLm(arr, HandLandmarkIndex.INDEX_TIP, 0.38f, 0.36f)
    setLm(arr, HandLandmarkIndex.MIDDLE_MCP, 0.50f, 0.60f)
    setLm(arr, HandLandmarkIndex.MIDDLE_PIP, 0.50f, 0.52f)
    setLm(arr, HandLandmarkIndex.MIDDLE_TIP, 0.50f, 0.32f)
    setLm(arr, HandLandmarkIndex.RING_PIP, 0.58f, 0.54f)
    setLm(arr, HandLandmarkIndex.RING_TIP, 0.60f, 0.36f)
    setLm(arr, HandLandmarkIndex.PINKY_MCP, 0.64f, 0.64f)
    setLm(arr, HandLandmarkIndex.PINKY_PIP, 0.66f, 0.58f)
    setLm(arr, HandLandmarkIndex.PINKY_TIP, 0.70f, 0.44f)
    return frame
  }

  private fun buildFistFrame(): MutableTrackingFrame {
    val frame = buildSyntheticHandFrame(0.12f)
    val arr = frame.hands[0].activeNormalized
    setLm(arr, HandLandmarkIndex.WRIST, 0.50f, 0.80f)
    setLm(arr, HandLandmarkIndex.THUMB_TIP, 0.50f, 0.62f)
    setLm(arr, HandLandmarkIndex.INDEX_PIP, 0.42f, 0.56f)
    setLm(arr, HandLandmarkIndex.INDEX_TIP, 0.44f, 0.64f)
    setLm(arr, HandLandmarkIndex.MIDDLE_MCP, 0.50f, 0.60f)
    setLm(arr, HandLandmarkIndex.MIDDLE_PIP, 0.50f, 0.54f)
    setLm(arr, HandLandmarkIndex.MIDDLE_TIP, 0.50f, 0.65f)
    setLm(arr, HandLandmarkIndex.RING_PIP, 0.57f, 0.56f)
    setLm(arr, HandLandmarkIndex.RING_TIP, 0.56f, 0.66f)
    setLm(arr, HandLandmarkIndex.PINKY_MCP, 0.63f, 0.64f)
    setLm(arr, HandLandmarkIndex.PINKY_PIP, 0.63f, 0.59f)
    setLm(arr, HandLandmarkIndex.PINKY_TIP, 0.61f, 0.68f)
    return frame
  }

  private fun setLm(arr: FloatArray, index: Int, x: Float, y: Float, z: Float = 0f) {
    val base = index * 3
    arr[base] = x
    arr[base + 1] = y
    arr[base + 2] = z
  }
}
