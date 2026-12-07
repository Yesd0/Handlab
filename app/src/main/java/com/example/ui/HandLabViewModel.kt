package com.example.ui

import android.app.Application
import android.os.SystemClock
import androidx.camera.view.PreviewView
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.viewModelScope
import com.example.camera.CameraController
import com.example.gesture.GestureDetectorEngine
import com.example.gesture.GestureEvent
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Coordinates the 3-thread HandLab pipeline:
 * 1. CameraX thread ([CameraController])
 * 2. MediaPipe ML thread ([HandLandmarkerEngine])
 * 3. Display refresh render loop ([stepRenderFrame]) driving 60-120 Hz Canvas overlay
 */
class HandLabViewModel(application: Application) : AndroidViewModel(application) {

  private val _uiState = MutableStateFlow(HandLabUiState())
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

  // Volatile hot-path config scalars read on render thread without allocations
  @Volatile private var predictionStrength: Float = TrackingConfig().predictionStrength
  @Volatile private var pinchStartThreshold: Float = TrackingConfig().pinchStartThreshold
  @Volatile private var pinchReleaseThreshold: Float = TrackingConfig().pinchReleaseThreshold
  @Volatile private var showLandmarksFlag: Boolean = TrackingConfig().showLandmarks
  @Volatile private var filterEnabledFlag: Boolean = TrackingConfig().filterEnabled

  private var lastRenderFrameNs: Long = 0L
  private var lastTelemetryPublishMs: Long = 0L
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

    // Observe gesture events Flow to keep a readable status ticker in the debug HUD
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
                String.format(Locale.US, "2-HAND PINCH %.0f px", event.distancePx)
              } else {
                "2-HAND PINCH END"
              }
          }
        _uiState.update { it.copy(lastEventSummary = summary) }
      }
    }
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
    synchronized(publishLock) { publishedFrame.clear() }
    _uiState.update { it.copy(useFrontCamera = !it.useFrontCamera, cameraError = null) }
  }

  fun toggleDebugPanel() {
    _uiState.update { it.copy(isDebugPanelOpen = !it.isDebugPanelOpen) }
  }

  fun setDebugPanelOpen(open: Boolean) {
    _uiState.update { it.copy(isDebugPanelOpen = open) }
  }

  fun resetTestSquare(viewWidth: Float, viewHeight: Float) {
    renderState.square.resetToCenter(viewWidth, viewHeight)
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
    val next = !_uiState.value.config.showLandmarks
    showLandmarksFlag = next
    renderState.showLandmarks = next
    updateConfig { it.copy(showLandmarks = next) }
  }

  fun resetTuningDefaults() {
    val defaults = TrackingConfig()
    predictionStrength = defaults.predictionStrength
    pinchStartThreshold = defaults.pinchStartThreshold
    pinchReleaseThreshold = defaults.pinchReleaseThreshold
    showLandmarksFlag = defaults.showLandmarks
    filterEnabledFlag = defaults.filterEnabled
    renderState.showLandmarks = defaults.showLandmarks
    renderState.filterEnabled = defaults.filterEnabled
    cameraController.setTrackingFpsCap(defaults.trackingFpsCap)
    landmarkerEngine.updateLiveFilterConfig(defaults.minCutoff, defaults.beta, defaults.filterEnabled)
    _uiState.update { it.copy(config = defaults) }
    scheduleConfidenceReload()
  }

  /**
   * Executed once per display VSYNC frame inside Compose [withFrameNanos].
   * Strictly zero heap allocations on steady-state frames.
   */
  fun stepRenderFrame(
    frameTimeNanos: Long,
    viewWidth: Float,
    viewHeight: Float,
    squareHalfSizePx: Float,
  ) {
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

    // 1. Copy latest MediaPipe frame into render-owned buffer only if sequence advanced
    synchronized(publishLock) {
      if (publishedFrame.sequenceId != lastCopiedSequenceId) {
        renderState.frame.copyFrom(publishedFrame)
        lastCopiedSequenceId = publishedFrame.sequenceId
      }
    }

    // Check for prolonged tracking stall (e.g., camera paused or model missing)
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

    // 3. Advance display-rate cursor interpolation & velocity prediction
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
    )

    // 4. Advance gesture state machine with smooth screen cursor coordinates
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

    // 5. Drive the pinch-draggable precision test square directly on the render loop
    renderState.square.updateWithCursor(
      cursorX = cursorPredictor.x,
      cursorY = cursorPredictor.y,
      cursorVisible = cursorPredictor.isVisible,
      gestureState = gestureSnap.state,
      viewWidth = viewWidth,
      viewHeight = viewHeight,
    )

    // 6. Publish HUD telemetry at ~15 Hz to avoid Compose text layout overhead every VSYNC
    if (nowMs - lastTelemetryPublishMs >= TELEMETRY_INTERVAL_MS) {
      lastTelemetryPublishMs = nowMs
      val snapshot =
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
      _uiState.update { it.copy(telemetry = snapshot) }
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
    cameraController.release()
    landmarkerEngine.close()
  }

  private companion object {
    const val TELEMETRY_INTERVAL_MS = 66L
    const val TRACKING_STALE_MS = 450L
  }
}
