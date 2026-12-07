package com.example.ui

import android.app.Application
import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import androidx.camera.view.PreviewView
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.viewModelScope
import com.example.camera.CameraController
import com.example.gesture.GestureDetectorEngine
import com.example.gesture.GestureEvent
import com.example.gesture.GestureState
import com.example.gesture.HandPose
import com.example.spatial.GlassStyle
import com.example.spatial.ProjectedWindowTransform
import com.example.spatial.SpatialAppType
import com.example.spatial.SpatialPoseTracker
import com.example.spatial.SpatialProjectionMath
import com.example.spatial.SpatialRoom
import com.example.spatial.SpatialTouchBridge
import com.example.spatial.SpatialWindowState
import com.example.tracking.CoordinateMapper
import com.example.tracking.CursorPredictor
import com.example.tracking.DelegateMode
import com.example.tracking.HandLandmarkIndex
import com.example.tracking.HandLandmarkerEngine
import com.example.tracking.MAX_HANDS
import com.example.tracking.ModelStatus
import com.example.tracking.MutableTrackingFrame
import com.example.tracking.RollingFpsCounter
import com.example.tracking.TrackingConfig
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Coordinates HandLab's full spatial computing pipeline:
 * 1. CameraX thread ([CameraController])
 * 2. MediaPipe ML thread ([HandLandmarkerEngine])
 * 3. Real 3D IMU orientation tracking ([SpatialPoseTracker])
 * 4. 60-120 Hz display-refresh render & projection loop ([stepRenderFrame])
 * 5. Pro Touch engine ([SpatialTouchBridge] + Anti-Dip Aim Lock + Two-Hand Resize + Open-Palm Dock)
 */
class HandLabViewModel(application: Application) : AndroidViewModel(application) {

  private val audioManager =
    application.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

  val touchBridge = SpatialTouchBridge()
  private val poseTracker = SpatialPoseTracker(application.applicationContext)

  private val initialRooms =
    listOf(
      SpatialRoom(id = "room_1", name = "Living Room"),
      SpatialRoom(id = "room_2", name = "Studio"),
    )

  private val initialWindows =
    listOf(
      SpatialWindowState(
        id = "win_youtube_1",
        appType = SpatialAppType.YOUTUBE,
        title = "YouTube",
        roomId = "room_1",
        anchorYawDeg = 0f,
        anchorPitchDeg = -2f,
        depthMeters = 1.35f,
        widthDp = 330f,
        heightDp = 285f,
        isWorldLocked = true,
        zIndex = 10f,
        url = "https://m.youtube.com",
      ),
      SpatialWindowState(
        id = "win_notes_2",
        appType = SpatialAppType.NOTES,
        title = "Studio Notes",
        roomId = "room_2",
        anchorYawDeg = 0f,
        anchorPitchDeg = 0f,
        depthMeters = 1.35f,
        widthDp = 290f,
        heightDp = 220f,
        isWorldLocked = true,
        zIndex = 10f,
        noteText = "Room 2 (Studio) — Place a different display here while YouTube stays anchored in Living Room!",
      ),
    )

  private val _uiState =
    MutableStateFlow(
      HandLabUiState(
        rooms = initialRooms,
        activeRoomId = "room_1",
        windows = initialWindows,
        focusedWindowId = "win_youtube_1",
        isOrientationSensorAvailable = poseTracker.isSensorAvailable,
      )
    )
  val uiState: StateFlow<HandLabUiState> = _uiState.asStateFlow()

  private val gestureDetector = GestureDetectorEngine()
  val gestureEvents: SharedFlow<GestureEvent> = gestureDetector.events

  private val cursorPredictor = CursorPredictor()
  private val renderFpsCounter = RollingFpsCounter(windowSize = 60)

  // Synchronized double-buffer slot between MediaPipe callback thread and UI render loop
  private val publishLock = Any()
  private val publishedFrame = MutableTrackingFrame()
  private var lastCopiedSequenceId = -1L

  // Reusable state owned strictly by the UI render loop (zero per-frame allocations)
  val renderState =
    RenderLoopState(
      frame = MutableTrackingFrame(),
      cursor = cursorPredictor,
      square = MutableTestSquareState(),
      gestureSnapshot = gestureDetector.snapshot,
    )

  // Volatile hot-path config scalars
  @Volatile private var predictionStrength: Float = TrackingConfig().predictionStrength
  @Volatile private var pinchStartThreshold: Float = TrackingConfig().pinchStartThreshold
  @Volatile private var pinchReleaseThreshold: Float = TrackingConfig().pinchReleaseThreshold
  @Volatile private var showLandmarksFlag: Boolean = TrackingConfig().showLandmarks
  @Volatile private var filterEnabledFlag: Boolean = TrackingConfig().filterEnabled
  @Volatile private var spatial3dEnabledFlag: Boolean = TrackingConfig().spatial3dEnabled
  @Volatile private var antiDipEnabledFlag: Boolean = TrackingConfig().antiDipEnabled
  @Volatile private var ergonomicZoneEnabledFlag: Boolean = TrackingConfig().ergonomicZoneEnabled
  @Volatile private var spatialSoundEnabledFlag: Boolean = TrackingConfig().spatialSoundEnabled
  @Volatile private var showCalibrationBoxFlag: Boolean = TrackingConfig().showCalibrationBox

  // Reusable scratch arrays for zero-alloc per-frame math
  private val aimAnchorXY = FloatArray(2)
  private val dragAngleDelta = FloatArray(2)

  // Render-loop interaction state
  private var lastRenderFrameNs: Long = 0L
  private var lastTelemetryPublishMs: Long = 0L
  private var lastViewWidthPx: Float = 1080f
  private var lastViewHeightPx: Float = 2400f
  private var lastDensity: Float = 2.75f
  private var nextWindowCounter = 3
  private var nextZIndex = 20f

  // Pinch drag / two-hand resize / open-palm hold state
  private var wasPrimaryPinching = false
  private var activeDragWindowId: String? = null
  private var prevDragCursorX = 0f
  private var prevDragCursorY = 0f

  private var wasTwoHandResizing = false
  private var resizeWindowId: String? = null
  private var resizeStartDistancePx = 1f
  private var resizeStartWidthDp = 320f
  private var resizeStartHeightDp = 260f

  private var openPalmHoldStartMs = -1L
  private var openPalmTriggeredCurrentHold = false
  private var lastHoveredTargetId: String? = null

  private var confidenceReloadJob: Job? = null

  private val landmarkerEngine =
    HandLandmarkerEngine(
      context = application.applicationContext,
      onFrameTracked = ::onTrackingResultReceived,
      onStatusChanged = ::onEngineStatusChanged,
    )

  private val cameraController =
    CameraController(
      context = application.applicationContext,
      onFrameForTracking = { imageProxy, isFront ->
        landmarkerEngine.processImageProxy(imageProxy, isFront)
      },
      onCameraError = { err -> _uiState.update { it.copy(cameraError = err) } },
    )

  init {
    val initialConfig = _uiState.value.config
    cameraController.setTrackingFpsCap(initialConfig.trackingFpsCap)
    landmarkerEngine.initialize(initialConfig)

    viewModelScope.launch {
      gestureEvents.collect { event ->
        val summary =
          when (event) {
            is GestureEvent.PinchStarted ->
              String.format(Locale.US, "PINCH START (ratio %.2f)", event.pinchRatio)
            is GestureEvent.DragMoved ->
              String.format(Locale.US, "DRAG (%d, %d)", event.x.toInt(), event.y.toInt())
            is GestureEvent.PinchReleased ->
              if (event.wasDragging) "DRAG RELEASED" else "PINCH RELEASED"
            is GestureEvent.PoseChanged -> "${event.handLabel.uppercase()} ${event.pose.displayLabel}"
            is GestureEvent.TwoHandPinchUpdated ->
              if (event.active) {
                String.format(Locale.US, "2-HAND RESIZE %.0f px", event.distancePx)
              } else {
                "2-HAND RESIZE END"
              }
          }
        _uiState.update { it.copy(lastEventSummary = summary) }
      }
    }
  }

  fun startSpatialSensors() {
    poseTracker.start()
  }

  fun stopSpatialSensors() {
    poseTracker.stop()
  }

  fun bindCamera(lifecycleOwner: LifecycleOwner, previewView: PreviewView) {
    _uiState.update { it.copy(cameraError = null) }
    cameraController.bind(
      lifecycleOwner = lifecycleOwner,
      previewView = previewView,
      useFrontCamera = _uiState.value.useFrontCamera,
    )
  }

  fun unbindCamera() {
    cameraController.unbind()
  }

  fun toggleCameraFacing() {
    cursorPredictor.reset()
    gestureDetector.reset()
    touchBridge.cancelActiveWebViewTouch()
    synchronized(publishLock) { publishedFrame.clear() }
    _uiState.update { it.copy(useFrontCamera = !it.useFrontCamera, cameraError = null) }
  }

  fun toggleDock() {
    playSpatialClick()
    _uiState.update { it.copy(isDockOpen = !it.isDockOpen) }
  }

  fun setDockOpen(open: Boolean) {
    _uiState.update { it.copy(isDockOpen = open) }
  }

  fun recenter3dSpace() {
    playSpatialClick()
    poseTracker.recenter()
    // Bring the currently focused window in this room gently to (0°, 0°) if user has no visible screens
    val state = _uiState.value
    val roomWindows = state.windows.filter { it.roomId == state.activeRoomId }
    val hasVisible = roomWindows.any { state.projectedTransforms[it.id]?.isVisibleInFront == true }
    if (!hasVisible && roomWindows.isNotEmpty()) {
      val targetId = state.focusedWindowId?.takeIf { id -> roomWindows.any { it.id == id } }
        ?: roomWindows.last().id
      _uiState.update { current ->
        current.copy(
          windows =
            current.windows.map { win ->
              if (win.id == targetId) win.copy(anchorYawDeg = 0f, anchorPitchDeg = 0f) else win
            }
        )
      }
    }
  }

  fun selectRoom(roomId: String) {
    playSpatialClick()
    touchBridge.cancelActiveWebViewTouch()
    activeDragWindowId = null
    _uiState.update { state ->
      val firstInRoom = state.windows.lastOrNull { it.roomId == roomId }?.id
      state.copy(
        activeRoomId = roomId,
        focusedWindowId = firstInRoom,
        draggingWindowId = null,
      )
    }
  }

  fun addRoom() {
    playSpatialClick()
    _uiState.update { state ->
      val nextIdx = state.rooms.size + 1
      val newRoom = SpatialRoom(id = "room_$nextIdx", name = "Room $nextIdx")
      state.copy(
        rooms = state.rooms + newRoom,
        activeRoomId = newRoom.id,
        focusedWindowId = null,
      )
    }
  }

  /**
   * Launches a floating spatial app right in front of where the user is currently looking
   * in the active 3D room.
   */
  fun launchApp(appType: SpatialAppType) {
    playSpatialClick()
    val state = _uiState.value
    val activeRoom = state.activeRoomId

    // Reuse existing Settings window in this room instead of spawning duplicates
    if (appType == SpatialAppType.SETTINGS) {
      val existingSettings =
        state.windows.firstOrNull { it.appType == SpatialAppType.SETTINGS && it.roomId == activeRoom }
      if (existingSettings != null) {
        val yaw = if (spatial3dEnabledFlag) poseTracker.yawDeg else 0f
        val pitch = if (spatial3dEnabledFlag) poseTracker.pitchDeg.coerceIn(-25f, 25f) else 0f
        nextZIndex += 1f
        _uiState.update { cur ->
          cur.copy(
            isDockOpen = false,
            focusedWindowId = existingSettings.id,
            windows =
              cur.windows.map {
                if (it.id == existingSettings.id) {
                  it.copy(anchorYawDeg = yaw, anchorPitchDeg = pitch, zIndex = nextZIndex)
                } else {
                  it
                }
              },
          )
        }
        return
      }
    }

    val yaw = if (spatial3dEnabledFlag) poseTracker.yawDeg else 0f
    val pitch = if (spatial3dEnabledFlag) poseTracker.pitchDeg.coerceIn(-25f, 25f) else 0f
    val id = "win_${appType.name.lowercase()}_${nextWindowCounter++}"
    nextZIndex += 1f

    val newWindow =
      when (appType) {
        SpatialAppType.YOUTUBE ->
          SpatialWindowState(
            id = id,
            appType = appType,
            title = "YouTube",
            roomId = activeRoom,
            anchorYawDeg = yaw,
            anchorPitchDeg = pitch,
            widthDp = 330f,
            heightDp = 285f,
            zIndex = nextZIndex,
            url = "https://m.youtube.com",
          )
        SpatialAppType.BROWSER ->
          SpatialWindowState(
            id = id,
            appType = appType,
            title = "Spatial Web",
            roomId = activeRoom,
            anchorYawDeg = yaw,
            anchorPitchDeg = pitch,
            widthDp = 330f,
            heightDp = 290f,
            zIndex = nextZIndex,
            url = "https://www.google.com",
          )
        SpatialAppType.NOTES ->
          SpatialWindowState(
            id = id,
            appType = appType,
            title = "Spatial Notes",
            roomId = activeRoom,
            anchorYawDeg = yaw,
            anchorPitchDeg = pitch,
            widthDp = 280f,
            heightDp = 215f,
            zIndex = nextZIndex,
          )
        SpatialAppType.SETTINGS ->
          SpatialWindowState(
            id = id,
            appType = appType,
            title = "HandLab Settings",
            roomId = activeRoom,
            anchorYawDeg = yaw,
            anchorPitchDeg = pitch,
            widthDp = 332f,
            heightDp = 390f,
            zIndex = nextZIndex,
          )
      }

    _uiState.update { cur ->
      cur.copy(
        isDockOpen = false,
        windows = cur.windows + newWindow,
        focusedWindowId = newWindow.id,
      )
    }
  }

  fun focusWindow(windowId: String) {
    nextZIndex += 1f
    _uiState.update { state ->
      state.copy(
        focusedWindowId = windowId,
        windows =
          state.windows.map { win ->
            if (win.id == windowId) win.copy(zIndex = nextZIndex) else win
          },
      )
    }
  }

  fun closeWindow(windowId: String) {
    playSpatialClick()
    touchBridge.unregisterWebView(windowId)
    if (activeDragWindowId == windowId) activeDragWindowId = null
    _uiState.update { state ->
      val remaining = state.windows.filterNot { it.id == windowId }
      val nextFocused = remaining.lastOrNull { it.roomId == state.activeRoomId }?.id
      state.copy(
        windows = remaining,
        focusedWindowId = nextFocused,
        draggingWindowId = if (state.draggingWindowId == windowId) null else state.draggingWindowId,
      )
    }
  }

  fun toggleWindowWorldLock(windowId: String) {
    playSpatialClick()
    val camYaw = poseTracker.yawDeg
    val camPitch = poseTracker.pitchDeg
    _uiState.update { state ->
      state.copy(
        windows =
          state.windows.map { win ->
            if (win.id != windowId) return@map win
            val nextLocked = !win.isWorldLocked
            if (nextLocked) {
              // Anchor right where it currently sits in 3D room space
              win.copy(
                isWorldLocked = true,
                anchorYawDeg = SpatialProjectionMath.wrapAngleDeg(camYaw + win.anchorYawDeg),
                anchorPitchDeg = (camPitch + win.anchorPitchDeg).coerceIn(-55f, 55f),
              )
            } else {
              // Follow mode: store relative offset from center
              val relYaw = SpatialProjectionMath.shortestAngleDeltaDeg(win.anchorYawDeg, camYaw).coerceIn(-28f, 28f)
              val relPitch = (win.anchorPitchDeg - camPitch).coerceIn(-24f, 24f)
              win.copy(isWorldLocked = false, anchorYawDeg = relYaw, anchorPitchDeg = relPitch)
            }
          }
      )
    }
  }

  fun dragWindowByScreenDelta(windowId: String, deltaXPx: Float, deltaYPx: Float) {
    SpatialProjectionMath.screenDeltaToAngleDelta(deltaXPx, deltaYPx, lastViewWidthPx, dragAngleDelta)
    val dYaw = dragAngleDelta[0]
    val dPitch = dragAngleDelta[1]
    _uiState.update { state ->
      state.copy(
        windows =
          state.windows.map { win ->
            if (win.id != windowId) return@map win
            val newYaw =
              if (win.isWorldLocked && spatial3dEnabledFlag) {
                SpatialProjectionMath.wrapAngleDeg(win.anchorYawDeg + dYaw)
              } else {
                (win.anchorYawDeg + dYaw).coerceIn(-35f, 35f)
              }
            val newPitch = (win.anchorPitchDeg + dPitch).coerceIn(-55f, 55f)
            win.copy(anchorYawDeg = newYaw, anchorPitchDeg = newPitch)
          }
      )
    }
  }

  fun resizeWindowByPixels(windowId: String, deltaXPx: Float, deltaYPx: Float) {
    val dW = deltaXPx / maxOf(1f, lastDensity)
    val dH = deltaYPx / maxOf(1f, lastDensity)
    _uiState.update { state ->
      state.copy(
        windows =
          state.windows.map { win ->
            if (win.id != windowId) return@map win
            win.copy(
              widthDp = (win.widthDp + dW).coerceIn(220f, 520f),
              heightDp = (win.heightDp + dH).coerceIn(170f, 520f),
            )
          }
      )
    }
  }

  fun updateWindowNoteText(windowId: String, text: String) {
    _uiState.update { state ->
      state.copy(
        windows = state.windows.map { if (it.id == windowId) it.copy(noteText = text) else it }
      )
    }
  }

  fun updateWindowUrl(windowId: String, url: String) {
    _uiState.update { state ->
      state.copy(
        windows = state.windows.map { if (it.id == windowId) it.copy(url = url) else it }
      )
    }
  }

  // --- Glass, 3D Space, Pro Touch, & Filter Settings ---

  fun selectGlassStyle(style: GlassStyle) {
    playSpatialClick()
    updateConfig { it.copy(glassStyle = style) }
  }

  fun updateGlassOpacity(opacity: Float) {
    updateConfig { it.copy(glassOpacity = opacity.coerceIn(0.18f, 0.92f)) }
  }

  fun toggleSpatial3d() {
    playSpatialClick()
    val next = !_uiState.value.config.spatial3dEnabled
    spatial3dEnabledFlag = next
    updateConfig { it.copy(spatial3dEnabled = next) }
  }

  fun toggleAntiDip() {
    playSpatialClick()
    val next = !_uiState.value.config.antiDipEnabled
    antiDipEnabledFlag = next
    updateConfig { it.copy(antiDipEnabled = next) }
  }

  fun toggleErgonomicZone() {
    playSpatialClick()
    val next = !_uiState.value.config.ergonomicZoneEnabled
    ergonomicZoneEnabledFlag = next
    updateConfig { it.copy(ergonomicZoneEnabled = next) }
  }

  fun toggleSpatialSound() {
    val next = !_uiState.value.config.spatialSoundEnabled
    spatialSoundEnabledFlag = next
    updateConfig { it.copy(spatialSoundEnabled = next) }
    if (next) playSpatialClick()
  }

  fun toggleCalibrationBox() {
    playSpatialClick()
    val next = !_uiState.value.config.showCalibrationBox
    showCalibrationBoxFlag = next
    renderState.showCalibrationBox = next
    updateConfig { it.copy(showCalibrationBox = next) }
  }

  fun updateMinCutoff(value: Float) {
    val clamped = value.coerceIn(0.05f, 5.0f)
    updateConfig { it.copy(minCutoff = clamped) }
    landmarkerEngine.updateLiveFilterConfig(clamped, _uiState.value.config.beta, filterEnabledFlag)
  }

  fun updateBeta(value: Float) {
    val clamped = value.coerceIn(0.0f, 1.5f)
    updateConfig { it.copy(beta = clamped) }
    landmarkerEngine.updateLiveFilterConfig(_uiState.value.config.minCutoff, clamped, filterEnabledFlag)
  }

  fun updatePinchStartThreshold(value: Float) {
    val clampedStart = value.coerceIn(0.15f, 0.65f)
    val currentRelease = _uiState.value.config.pinchReleaseThreshold
    val adjustedRelease = currentRelease.coerceAtLeast(clampedStart + 0.05f).coerceAtMost(0.85f)
    pinchStartThreshold = clampedStart
    pinchReleaseThreshold = adjustedRelease
    updateConfig {
      it.copy(pinchStartThreshold = clampedStart, pinchReleaseThreshold = adjustedRelease)
    }
  }

  fun updatePinchReleaseThreshold(value: Float) {
    val currentStart = _uiState.value.config.pinchStartThreshold
    val clampedRelease = value.coerceIn(currentStart + 0.05f, 0.85f)
    pinchReleaseThreshold = clampedRelease
    updateConfig { it.copy(pinchReleaseThreshold = clampedRelease) }
  }

  fun updatePredictionStrength(value: Float) {
    val clamped = value.coerceIn(0f, 1f)
    predictionStrength = clamped
    updateConfig { it.copy(predictionStrength = clamped) }
  }

  fun updateDetectionConfidence(value: Float) {
    val clamped = value.coerceIn(0.1f, 0.95f)
    updateConfig { it.copy(minDetectionConfidence = clamped) }
    scheduleConfidenceReload()
  }

  fun updateTrackingConfidence(value: Float) {
    val clamped = value.coerceIn(0.1f, 0.95f)
    updateConfig { it.copy(minTrackingConfidence = clamped) }
    scheduleConfidenceReload()
  }

  fun updateTrackingFpsCap(fps: Int) {
    val clamped = fps.coerceIn(10, 60)
    cameraController.setTrackingFpsCap(clamped)
    updateConfig { it.copy(trackingFpsCap = clamped) }
  }

  fun toggleFilterEnabled() {
    playSpatialClick()
    val next = !_uiState.value.config.filterEnabled
    filterEnabledFlag = next
    renderState.filterEnabled = next
    updateConfig { it.copy(filterEnabled = next) }
    landmarkerEngine.updateLiveFilterConfig(
      _uiState.value.config.minCutoff,
      _uiState.value.config.beta,
      next,
    )
  }

  fun toggleShowLandmarks() {
    playSpatialClick()
    val next = !_uiState.value.config.showLandmarks
    showLandmarksFlag = next
    renderState.showLandmarks = next
    updateConfig { it.copy(showLandmarks = next) }
  }

  fun resetTuningDefaults() {
    playSpatialClick()
    val defaults = TrackingConfig()
    predictionStrength = defaults.predictionStrength
    pinchStartThreshold = defaults.pinchStartThreshold
    pinchReleaseThreshold = defaults.pinchReleaseThreshold
    showLandmarksFlag = defaults.showLandmarks
    filterEnabledFlag = defaults.filterEnabled
    spatial3dEnabledFlag = defaults.spatial3dEnabled
    antiDipEnabledFlag = defaults.antiDipEnabled
    ergonomicZoneEnabledFlag = defaults.ergonomicZoneEnabled
    spatialSoundEnabledFlag = defaults.spatialSoundEnabled
    showCalibrationBoxFlag = defaults.showCalibrationBox
    renderState.showLandmarks = defaults.showLandmarks
    renderState.filterEnabled = defaults.filterEnabled
    renderState.showCalibrationBox = defaults.showCalibrationBox
    cameraController.setTrackingFpsCap(defaults.trackingFpsCap)
    landmarkerEngine.updateLiveFilterConfig(defaults.minCutoff, defaults.beta, defaults.filterEnabled)
    _uiState.update { it.copy(config = defaults) }
    scheduleConfidenceReload()
  }

  /**
   * Executed once per display VSYNC frame inside Compose [withFrameNanos].
   */
  fun stepRenderFrame(
    frameTimeNanos: Long,
    viewWidth: Float,
    viewHeight: Float,
    density: Float,
    squareHalfSizePx: Float,
  ) {
    lastViewWidthPx = viewWidth
    lastViewHeightPx = viewHeight
    lastDensity = density

    val nowNs = SystemClock.elapsedRealtimeNanos()
    val nowMs = SystemClock.uptimeMillis()
    val renderFps = renderFpsCounter.recordFrame(nowNs)

    val dtSec =
      if (lastRenderFrameNs == 0L) {
        1f / 60f
      } else {
        ((frameTimeNanos - lastRenderFrameNs) * 1e-9).toFloat().coerceIn(0.001f, 0.05f)
      }
    lastRenderFrameNs = frameTimeNanos

    renderState.square.ensureInitialized(viewWidth, viewHeight, squareHalfSizePx)
    renderState.showLandmarks = showLandmarksFlag
    renderState.filterEnabled = filterEnabledFlag
    renderState.showCalibrationBox = showCalibrationBoxFlag

    // 1. Copy latest MediaPipe frame into render-owned buffer only when sequence advances
    synchronized(publishLock) {
      if (publishedFrame.sequenceId != lastCopiedSequenceId) {
        renderState.frame.copyFrom(publishedFrame)
        lastCopiedSequenceId = publishedFrame.sequenceId
      }
    }

    val frameAgeMs =
      if (renderState.frame.resultTimestampMs > 0L) {
        nowMs - renderState.frame.resultTimestampMs
      } else {
        Long.MAX_VALUE
      }
    val frameFresh = frameAgeMs <= TRACKING_STALE_MS
    val activeFrame = renderState.frame

    // 2. Map normalized landmarks -> FILL_CENTER screen pixels (zero allocation)
    var hasPrimaryHand = false
    var indexScreenX = cursorPredictor.x
    var indexScreenY = cursorPredictor.y

    if (frameFresh && viewWidth > 0f && viewHeight > 0f && activeFrame.imageWidth > 0) {
      for (slot in 0 until MAX_HANDS) {
        val hand = activeFrame.hands[slot]
        if (hand.present) {
          CoordinateMapper.mapAllLandmarks(
            normalizedXYZ = hand.activeNormalized,
            outScreenXY = hand.screenXY,
            imageWidth = activeFrame.imageWidth,
            imageHeight = activeFrame.imageHeight,
            viewWidth = viewWidth,
            viewHeight = viewHeight,
          )
        }
      }

      val primarySlot = activeFrame.primaryHandSlot
      if (primarySlot in 0 until MAX_HANDS && activeFrame.hands[primarySlot].present) {
        hasPrimaryHand = true
        val screenXY = activeFrame.hands[primarySlot].screenXY
        indexScreenX = screenXY[HandLandmarkIndex.INDEX_TIP * 2]
        indexScreenY = screenXY[HandLandmarkIndex.INDEX_TIP * 2 + 1]
      }
    } else if (!frameFresh && activeFrame.handCount > 0) {
      activeFrame.clear()
    }

    // 3. Advance display-rate cursor interpolation, ergonomic zone, & velocity prediction
    cursorPredictor.step(
      frameTimeNanos = frameTimeNanos,
      dtSec = dtSec,
      hasHand = hasPrimaryHand,
      trackedScreenX = indexScreenX,
      trackedScreenY = indexScreenY,
      trackingSequenceId = activeFrame.sequenceId,
      predictionStrength = predictionStrength,
      isPinching = gestureDetector.snapshot.isPrimaryPinching,
      viewWidth = viewWidth,
      viewHeight = viewHeight,
      ergonomicZoneEnabled = ergonomicZoneEnabledFlag,
    )

    // 4. Advance gesture state machine
    val gestureSnap =
      gestureDetector.process(
        frame = activeFrame,
        cursorScreenX = cursorPredictor.x,
        cursorScreenY = cursorPredictor.y,
        pinchStartThreshold = pinchStartThreshold,
        pinchReleaseThreshold = pinchReleaseThreshold,
        nowMs = nowMs,
      )
    renderState.gestureSnapshot = gestureSnap

    // 5. Optional calibration test square
    if (showCalibrationBoxFlag) {
      renderState.square.updateWithCursor(
        cursorX = cursorPredictor.x,
        cursorY = cursorPredictor.y,
        cursorVisible = cursorPredictor.isVisible,
        gestureState = gestureSnap.state,
        viewWidth = viewWidth,
        viewHeight = viewHeight,
      )
    }

    // 6. Open-Palm hold gesture (0.45s) -> summon/dismiss floating Spatial App Dock
    updateOpenPalmDockGesture(gestureSnap.primaryPose, hasPrimaryHand, nowMs)

    // 7. Project all floating windows in active room using live 3D IMU orientation
    val camYaw = poseTracker.yawDeg
    val camPitch = poseTracker.pitchDeg
    val stateNow = _uiState.value
    val activeRoomWindows = stateNow.windows.filter { it.roomId == stateNow.activeRoomId }
    val projectedMap = HashMap<String, ProjectedWindowTransform>(activeRoomWindows.size)
    var leftOffscreen = 0
    var rightOffscreen = 0

    for (win in activeRoomWindows) {
      val proj =
        SpatialProjectionMath.projectWindow(
          window = win,
          cameraYawDeg = camYaw,
          cameraPitchDeg = camPitch,
          spatial3dEnabled = spatial3dEnabledFlag,
          viewWidthPx = viewWidth,
          viewHeightPx = viewHeight,
          density = density,
        )
      projectedMap[win.id] = proj
      if (!proj.isVisibleInFront) {
        if (proj.deltaYawDeg < 0f) leftOffscreen++ else rightOffscreen++
      }
    }
    renderState.offscreenLeftCount = leftOffscreen
    renderState.offscreenRightCount = rightOffscreen

    // 8. Spatial hand interactions: Hover, Anti-Dip Pinch Click, 3D Window Grab, WebView Touch, Two-Hand Resize
    val hoveredId =
      if (cursorPredictor.isVisible) {
        touchBridge.findHoveredTargetId(cursorPredictor.x, cursorPredictor.y)
      } else {
        null
      }
    handleSpatialHandInteractions(
      frameTimeNanos = frameTimeNanos,
      gestureSnap = gestureSnap,
      activeRoomWindows = activeRoomWindows,
      projectedMap = projectedMap,
      density = density,
    )

    // 9. Update Compose transforms & telemetry cleanly
    val publishTelemetry = nowMs - lastTelemetryPublishMs >= TELEMETRY_INTERVAL_MS
    val hoverChanged = hoveredId != lastHoveredTargetId
    if (hoverChanged) lastHoveredTargetId = hoveredId

    if (publishTelemetry) {
      lastTelemetryPublishMs = nowMs
      val telemetry =
        TelemetrySnapshot(
          cameraFps = cameraController.cameraFps,
          trackingFps = landmarkerEngine.trackingFps,
          renderFps = renderFps,
          latencyMs = if (frameFresh) activeFrame.latencyMs else 0f,
          gestureState = gestureSnap.state,
          primaryPose = gestureSnap.primaryPose,
          secondaryPose = gestureSnap.secondaryPose,
          pinchRatio = gestureSnap.pinchRatio,
          handConfidence = gestureSnap.primaryHandConfidence,
          handCount = if (frameFresh) activeFrame.handCount else 0,
          isTwoHandPinching = gestureSnap.isTwoHandPinching,
          twoHandDistancePx = gestureSnap.twoHandDistancePx,
        )
      _uiState.update { cur ->
        cur.copy(
          projectedTransforms = projectedMap,
          cameraYawDeg = camYaw,
          cameraPitchDeg = camPitch,
          hoveredTargetId = hoveredId,
          draggingWindowId = activeDragWindowId,
          telemetry = telemetry,
        )
      }
    } else if (activeRoomWindows.isNotEmpty() || hoverChanged) {
      // Keep 3D spatial window projection silky smooth at display refresh rate when turning head/device
      _uiState.update { cur ->
        cur.copy(
          projectedTransforms = projectedMap,
          hoveredTargetId = hoveredId,
          draggingWindowId = activeDragWindowId,
        )
      }
    }
  }

  private fun updateOpenPalmDockGesture(pose: HandPose, hasHand: Boolean, nowMs: Long) {
    if (hasHand && pose == HandPose.OPEN_PALM && activeDragWindowId == null && !touchBridge.isTouchingWebView()) {
      if (openPalmHoldStartMs < 0L) {
        openPalmHoldStartMs = nowMs
        openPalmTriggeredCurrentHold = false
      }
      val elapsed = nowMs - openPalmHoldStartMs
      renderState.openPalmHoldProgress = (elapsed.toFloat() / OPEN_PALM_HOLD_MS).coerceIn(0f, 1f)
      if (elapsed >= OPEN_PALM_HOLD_MS && !openPalmTriggeredCurrentHold) {
        openPalmTriggeredCurrentHold = true
        toggleDock()
        renderState.openPalmHoldProgress = 0f
      }
    } else {
      openPalmHoldStartMs = -1L
      openPalmTriggeredCurrentHold = false
      renderState.openPalmHoldProgress = 0f
    }
  }

  private fun handleSpatialHandInteractions(
    frameTimeNanos: Long,
    gestureSnap: com.example.gesture.MutableGestureSnapshot,
    activeRoomWindows: List<SpatialWindowState>,
    projectedMap: Map<String, ProjectedWindowTransform>,
    density: Float,
  ) {
    // A. Two-Hand Pinch -> Resize focused floating window smoothly
    if (gestureSnap.isTwoHandPinching && gestureSnap.twoHandDistancePx > 20f) {
      if (!wasTwoHandResizing) {
        wasTwoHandResizing = true
        touchBridge.cancelActiveWebViewTouch()
        activeDragWindowId = null
        val targetWin =
          _uiState.value.focusedWindowId?.let { fid -> activeRoomWindows.firstOrNull { it.id == fid } }
            ?: activeRoomWindows.maxByOrNull { it.zIndex }
        if (targetWin != null) {
          resizeWindowId = targetWin.id
          resizeStartDistancePx = gestureSnap.twoHandDistancePx
          resizeStartWidthDp = targetWin.widthDp
          resizeStartHeightDp = targetWin.heightDp
        }
      } else {
        val targetId = resizeWindowId
        if (targetId != null && resizeStartDistancePx > 20f) {
          val ratio = (gestureSnap.twoHandDistancePx / resizeStartDistancePx).coerceIn(0.65f, 1.85f)
          val newW = (resizeStartWidthDp * ratio).coerceIn(220f, 520f)
          val newH = (resizeStartHeightDp * ratio).coerceIn(170f, 520f)
          _uiState.update { state ->
            state.copy(
              windows =
                state.windows.map {
                  if (it.id == targetId) it.copy(widthDp = newW, heightDp = newH) else it
                }
            )
          }
        }
      }
      wasPrimaryPinching = gestureSnap.isPrimaryPinching
      return
    } else if (wasTwoHandResizing) {
      wasTwoHandResizing = false
      resizeWindowId = null
    }

    // B. Primary Hand Single Pinch -> Anti-Dip Click / 3D Window Drag / YouTube WebView Touch+Scroll
    val isPinching =
      cursorPredictor.isVisible &&
        (gestureSnap.state == GestureState.PINCH || gestureSnap.state == GestureState.DRAG)

    if (isPinching && !wasPrimaryPinching) {
      wasPrimaryPinching = true

      // Anti-Dip Aim Lock: sample where the user was aiming 65ms earlier before finger closed
      if (antiDipEnabledFlag) {
        cursorPredictor.sampleAimAnchor(frameTimeNanos, ANTI_DIP_LOOKBACK_MS, aimAnchorXY)
      } else {
        aimAnchorXY[0] = cursorPredictor.x
        aimAnchorXY[1] = cursorPredictor.y
      }
      val aimX = aimAnchorXY[0]
      val aimY = aimAnchorXY[1]

      // 1. Check Compose spatial hit targets first (Dock orbs, Close/Pin, Settings toggles, Web toolbar)
      if (touchBridge.tryClickHitTarget(aimX, aimY)) {
        playSpatialClick()
        return
      }

      // 2. Check visible windows top-to-bottom by zIndex
      val sortedWindows = activeRoomWindows.sortedByDescending { it.zIndex }
      val grabBarBandPx = 38f * density
      val headerBandPx = 42f * density

      for (win in sortedWindows) {
        val proj = projectedMap[win.id] ?: continue
        if (!proj.isVisibleInFront) continue

        // VisionOS Bottom Spatial Grab Bar OR Top Header Bar -> Grab & move window in 3D room!
        val inBottomBar =
          aimX >= proj.centerX - 80f * density &&
            aimX <= proj.centerX + 80f * density &&
            aimY >= proj.bottom - 8f * density &&
            aimY <= proj.bottom + grabBarBandPx

        val inHeaderBar =
          aimX >= proj.left &&
            aimX <= proj.right - 72f * density &&
            aimY >= proj.top &&
            aimY <= proj.top + headerBandPx

        if (inBottomBar || inHeaderBar) {
          focusWindow(win.id)
          activeDragWindowId = win.id
          prevDragCursorX = cursorPredictor.x
          prevDragCursorY = cursorPredictor.y
          playSpatialClick()
          return
        }

        // Inside WebView content -> inject real ACTION_DOWN for YouTube click & scroll!
        if (proj.contains(aimX, aimY)) {
          focusWindow(win.id)
          if (win.appType == SpatialAppType.YOUTUBE || win.appType == SpatialAppType.BROWSER) {
            if (touchBridge.onWebViewPinchDown(win.id, aimX, aimY)) {
              playSpatialClick()
            }
          }
          return
        }
      }
    } else if (isPinching && wasPrimaryPinching) {
      val dragId = activeDragWindowId
      if (dragId != null) {
        val dx = cursorPredictor.x - prevDragCursorX
        val dy = cursorPredictor.y - prevDragCursorY
        prevDragCursorX = cursorPredictor.x
        prevDragCursorY = cursorPredictor.y
        if (abs(dx) > 0.25f || abs(dy) > 0.25f) {
          dragWindowByScreenDelta(dragId, dx, dy)
        }
      } else if (touchBridge.isTouchingWebView()) {
        touchBridge.onWebViewPinchMove(cursorPredictor.x, cursorPredictor.y)
      }
    } else if (!isPinching && wasPrimaryPinching) {
      wasPrimaryPinching = false
      if (activeDragWindowId != null) {
        activeDragWindowId = null
        playSpatialClick()
      }
      if (touchBridge.isTouchingWebView()) {
        touchBridge.onWebViewPinchUp(cursorPredictor.x, cursorPredictor.y)
      }
    }
  }

  private fun playSpatialClick() {
    if (spatialSoundEnabledFlag) {
      runCatching { audioManager?.playSoundEffect(AudioManager.FX_KEY_CLICK, 0.45f) }
    }
  }

  private fun onTrackingResultReceived(frame: MutableTrackingFrame) {
    synchronized(publishLock) {
      publishedFrame.copyFrom(frame)
    }
  }

  private fun onEngineStatusChanged(
    status: ModelStatus,
    delegate: DelegateMode,
    message: String?,
  ) {
    _uiState.update {
      it.copy(
        modelStatus = status,
        delegateMode = delegate,
        statusMessage = message,
      )
    }
  }

  private fun updateConfig(transform: (TrackingConfig) -> TrackingConfig) {
    _uiState.update { state -> state.copy(config = transform(state.config)) }
  }

  private fun scheduleConfidenceReload() {
    confidenceReloadJob?.cancel()
    confidenceReloadJob =
      viewModelScope.launch {
        delay(220L)
        val cfg = _uiState.value.config
        landmarkerEngine.updateModelConfidence(
          minDetectionConfidence = cfg.minDetectionConfidence,
          minTrackingConfidence = cfg.minTrackingConfidence,
        )
      }
  }

  override fun onCleared() {
    super.onCleared()
    confidenceReloadJob?.cancel()
    poseTracker.stop()
    touchBridge.cancelActiveWebViewTouch()
    cameraController.release()
    landmarkerEngine.close()
  }

  private companion object {
    const val TELEMETRY_INTERVAL_MS = 66L
    const val TRACKING_STALE_MS = 450L
    const val OPEN_PALM_HOLD_MS = 450L
    const val ANTI_DIP_LOOKBACK_MS = 65L
  }
}
