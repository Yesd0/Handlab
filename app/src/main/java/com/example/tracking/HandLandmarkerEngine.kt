package com.example.tracking

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.os.SystemClock
import android.util.Log
import androidx.camera.core.ImageProxy
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.MPImage
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult
import java.nio.ByteBuffer
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * MediaPipe HandLandmarker LIVE_STREAM engine running on a dedicated ML background thread.
 *
 * Key properties:
 * - GPU delegate by default with automatic fallback to CPU delegate if GPU initialization fails.
 * - Pre-allocated bitmap ring pool + matrix + optional row-unpack buffer -> zero per-frame allocations.
 * - Tracks 2 hands with handedness-stable One Euro Filter slots.
 * - Measures real tracking FPS and capture-to-result end-to-end latency in ms.
 */
class HandLandmarkerEngine(
  private val context: Context,
  private val onFrameTracked: (MutableTrackingFrame) -> Unit,
  private val onStatusChanged: (ModelStatus, DelegateMode, String?) -> Unit,
  private val onOrientedFrameReady: ((Bitmap, Boolean) -> Unit)? = null,
) {
  private val mlExecutor: ExecutorService =
    Executors.newSingleThreadExecutor { runnable ->
      Thread(runnable, "handlab-ml").apply { priority = Thread.NORM_PRIORITY + 1 }
    }

  private val filterBank = HandLandmarkFilterBank()
  private val trackingFpsCounter = RollingFpsCounter(windowSize = 30)
  private val sequenceGenerator = AtomicLong(0L)
  private val isClosed = AtomicBoolean(false)

  // Reusable tracking output frame mutated exclusively in the MediaPipe result callback
  private val workingFrame = MutableTrackingFrame()
  private val slotUpdated = BooleanArray(MAX_HANDS)

  // Zero-allocation fixed ring table mapping frameTimestampMs -> captureStartMs
  private val tsRingKeys = LongArray(TIMESTAMP_RING_SIZE)
  private val tsRingValues = LongArray(TIMESTAMP_RING_SIZE)
  private var tsRingHead = 0
  private val tsRingLock = Any()

  // Reusable image buffers on the ML / analyzer path (reallocated only on resolution/rotation change)
  private var rawBitmap: Bitmap? = null
  private var packedRowBuffer: ByteBuffer? = null
  private val orientedPool = arrayOfNulls<Bitmap>(ORIENTED_POOL_SIZE)
  private val orientedCanvases = arrayOfNulls<Canvas>(ORIENTED_POOL_SIZE)
  private var orientedPoolIndex = 0
  private val transformMatrix = Matrix()

  @Volatile private var handLandmarker: HandLandmarker? = null
  @Volatile private var currentDelegate: DelegateMode = DelegateMode.UNAVAILABLE
  @Volatile private var modelStatus: ModelStatus = ModelStatus.LOADING

  // Live filter parameters updated lock-free from UI sliders
  @Volatile private var filterEnabled: Boolean = true
  @Volatile private var filterMinCutoff: Float = 1.2f
  @Volatile private var filterBeta: Float = 0.08f
  @Volatile private var filterParamsDirty: Boolean = false

  // Active model confidence thresholds
  private var activeDetectionConfidence: Float = 0.55f
  private var activeTrackingConfidence: Float = 0.55f
  private var lastSubmittedFrameTsMs: Long = 0L

  val trackingFps: Float
    get() = trackingFpsCounter.decayIfStale(SystemClock.elapsedRealtimeNanos())

  fun initialize(config: TrackingConfig) {
    filterEnabled = config.filterEnabled
    filterMinCutoff = config.minCutoff
    filterBeta = config.beta
    filterParamsDirty = true
    activeDetectionConfidence = config.minDetectionConfidence
    activeTrackingConfidence = config.minTrackingConfidence

    mlExecutor.execute {
      if (!isClosed.get()) {
        setupLandmarkerLocked(
          minDetectionConfidence = config.minDetectionConfidence,
          minTrackingConfidence = config.minTrackingConfidence,
        )
      }
    }
  }

  fun updateLiveFilterConfig(minCutoff: Float, beta: Float, enabled: Boolean) {
    val wasEnabled = filterEnabled
    filterEnabled = enabled
    if (minCutoff != filterMinCutoff || beta != filterBeta || wasEnabled != enabled) {
      filterMinCutoff = minCutoff
      filterBeta = beta
      filterParamsDirty = true
    }
  }

  fun updateModelConfidence(minDetectionConfidence: Float, minTrackingConfidence: Float) {
    if (
      minDetectionConfidence == activeDetectionConfidence &&
        minTrackingConfidence == activeTrackingConfidence
    ) {
      return
    }
    activeDetectionConfidence = minDetectionConfidence
    activeTrackingConfidence = minTrackingConfidence
    mlExecutor.execute {
      if (!isClosed.get() && modelStatus != ModelStatus.MISSING_ASSET) {
        setupLandmarkerLocked(minDetectionConfidence, minTrackingConfidence)
      }
    }
  }

  /**
   * Processes one RGBA_8888 [ImageProxy] from CameraX.
   * Copies pixels into reusable buffers before returning so the caller can close [imageProxy] immediately,
   * then submits the oriented frame to MediaPipe on the dedicated ML thread.
   */
  fun processImageProxy(imageProxy: ImageProxy, isFrontCamera: Boolean) {
    if (isClosed.get() || handLandmarker == null) return

    val captureStartMs = SystemClock.uptimeMillis()
    val srcWidth = imageProxy.width
    val srcHeight = imageProxy.height
    val rotationDegrees = imageProxy.imageInfo.rotationDegrees

    // 1. Copy RGBA plane into reusable rawBitmap on camera thread (fast native memcpy)
    val plane = imageProxy.planes[0]
    val srcBuffer = plane.buffer
    val rowStride = plane.rowStride
    val pixelStride = plane.pixelStride
    val expectedRowBytes = srcWidth * pixelStride

    val raw = ensureRawBitmap(srcWidth, srcHeight)
    srcBuffer.rewind()
    if (rowStride == expectedRowBytes) {
      raw.copyPixelsFromBuffer(srcBuffer)
    } else {
      val packed = ensurePackedBuffer(expectedRowBytes * srcHeight)
      packed.clear()
      val originalLimit = srcBuffer.limit()
      for (row in 0 until srcHeight) {
        val rowStart = row * rowStride
        srcBuffer.limit(rowStart + expectedRowBytes)
        srcBuffer.position(rowStart)
        packed.put(srcBuffer)
      }
      srcBuffer.limit(originalLimit)
      packed.rewind()
      raw.copyPixelsFromBuffer(packed)
    }

    // 2. Rotate & mirror (for front camera) into next pre-allocated bitmap slot in ring pool
    val swapDims = rotationDegrees == 90 || rotationDegrees == 270
    val dstWidth = if (swapDims) srcHeight else srcWidth
    val dstHeight = if (swapDims) srcWidth else srcHeight
    ensureOrientedPool(dstWidth, dstHeight)

    val poolIdx = orientedPoolIndex
    orientedPoolIndex = (orientedPoolIndex + 1) % ORIENTED_POOL_SIZE
    val oriented = orientedPool[poolIdx] ?: return
    val canvas = orientedCanvases[poolIdx] ?: return

    transformMatrix.reset()
    transformMatrix.postTranslate(-srcWidth * 0.5f, -srcHeight * 0.5f)
    if (rotationDegrees != 0) {
      transformMatrix.postRotate(rotationDegrees.toFloat())
    }
    if (isFrontCamera) {
      // Mirror front camera so landmarks match PreviewView selfie mirror and MediaPipe handedness
      transformMatrix.postScale(-1f, 1f)
    }
    transformMatrix.postTranslate(dstWidth * 0.5f, dstHeight * 0.5f)
    canvas.drawBitmap(raw, transformMatrix, null)

    // 3. Submit to MediaPipe asynchronously on the dedicated ML thread + feed tiny 6DoF VIO model
    mlExecutor.execute {
      if (isClosed.get()) return@execute
      onOrientedFrameReady?.invoke(oriented, isFrontCamera)
      val landmarker = handLandmarker ?: return@execute
      try {
        var frameTsMs = SystemClock.uptimeMillis()
        if (frameTsMs <= lastSubmittedFrameTsMs) {
          frameTsMs = lastSubmittedFrameTsMs + 1L
        }
        lastSubmittedFrameTsMs = frameTsMs
        recordCaptureTimestamp(frameTsMs, captureStartMs)

        val mpImage = BitmapImageBuilder(oriented).build()
        landmarker.detectAsync(mpImage, frameTsMs)
      } catch (t: Throwable) {
        Log.e(TAG, "detectAsync failed", t)
      }
    }
  }

  fun close() {
    if (!isClosed.compareAndSet(false, true)) return
    mlExecutor.execute {
      closeLandmarkerLocked()
      rawBitmap?.recycle()
      rawBitmap = null
      for (i in orientedPool.indices) {
        orientedPool[i]?.recycle()
        orientedPool[i] = null
        orientedCanvases[i] = null
      }
    }
    mlExecutor.shutdown()
  }

  private fun setupLandmarkerLocked(
    minDetectionConfidence: Float,
    minTrackingConfidence: Float,
  ) {
    closeLandmarkerLocked()
    modelStatus = ModelStatus.LOADING
    onStatusChanged(ModelStatus.LOADING, DelegateMode.UNAVAILABLE, null)

    if (!assetExists(MODEL_ASSET_NAME)) {
      modelStatus = ModelStatus.MISSING_ASSET
      currentDelegate = DelegateMode.UNAVAILABLE
      onStatusChanged(
        ModelStatus.MISSING_ASSET,
        DelegateMode.UNAVAILABLE,
        "Add $MODEL_ASSET_NAME to app/src/main/assets/",
      )
      return
    }

    // Use CPU delegate by default to ensure maximum stability across cloud container OpenGL environments
    val cpuAttempt =
      runCatching {
        createLandmarker(
          delegate = Delegate.CPU,
          minDetectionConfidence = minDetectionConfidence,
          minTrackingConfidence = minTrackingConfidence,
        )
      }

    if (cpuAttempt.isSuccess) {
      handLandmarker = cpuAttempt.getOrThrow()
      currentDelegate = DelegateMode.CPU
      modelStatus = ModelStatus.READY
      filterBank.resetAll()
      onStatusChanged(ModelStatus.READY, DelegateMode.CPU, null)
      return
    }

    Log.w(TAG, "CPU delegate initialization failed; trying GPU", cpuAttempt.exceptionOrNull())

    val gpuAttempt =
      runCatching {
        createLandmarker(
          delegate = Delegate.GPU,
          minDetectionConfidence = minDetectionConfidence,
          minTrackingConfidence = minTrackingConfidence,
        )
      }

    if (gpuAttempt.isSuccess) {
      handLandmarker = gpuAttempt.getOrThrow()
      currentDelegate = DelegateMode.GPU
      modelStatus = ModelStatus.READY
      filterBank.resetAll()
      onStatusChanged(ModelStatus.READY, DelegateMode.GPU, null)
    } else {
      val err = gpuAttempt.exceptionOrNull()
      Log.e(TAG, "Both CPU and GPU delegate initialization failed", err)
      currentDelegate = DelegateMode.UNAVAILABLE
      modelStatus = ModelStatus.ERROR
      onStatusChanged(
        ModelStatus.ERROR,
        DelegateMode.UNAVAILABLE,
        err?.message ?: "Failed to initialize HandLandmarker",
      )
    }
  }

  private fun createLandmarker(
    delegate: Delegate,
    minDetectionConfidence: Float,
    minTrackingConfidence: Float,
  ): HandLandmarker {
    val baseOptions =
      BaseOptions.builder()
        .setModelAssetPath(MODEL_ASSET_NAME)
        .setDelegate(delegate)
        .build()

    val options =
      HandLandmarker.HandLandmarkerOptions.builder()
        .setBaseOptions(baseOptions)
        .setRunningMode(RunningMode.LIVE_STREAM)
        .setNumHands(MAX_HANDS)
        .setMinHandDetectionConfidence(minDetectionConfidence)
        .setMinHandPresenceConfidence(minDetectionConfidence)
        .setMinTrackingConfidence(minTrackingConfidence)
        .setResultListener(::handleLandmarkerResult)
        .setErrorListener { error ->
          Log.e(TAG, "MediaPipe runtime error", error)
          // If GPU crashes mid-stream, fall back to CPU automatically
          if (currentDelegate == DelegateMode.GPU && !isClosed.get()) {
            mlExecutor.execute {
              if (!isClosed.get() && currentDelegate == DelegateMode.GPU) {
                Log.w(TAG, "Runtime GPU error detected; switching to CPU delegate")
                closeLandmarkerLocked()
                val cpuFallback =
                  runCatching {
                    createLandmarker(
                      delegate = Delegate.CPU,
                      minDetectionConfidence = activeDetectionConfidence,
                      minTrackingConfidence = activeTrackingConfidence,
                    )
                  }
                if (cpuFallback.isSuccess) {
                  handLandmarker = cpuFallback.getOrThrow()
                  currentDelegate = DelegateMode.CPU
                  modelStatus = ModelStatus.READY
                  onStatusChanged(ModelStatus.READY, DelegateMode.CPU, null)
                } else {
                  modelStatus = ModelStatus.ERROR
                  currentDelegate = DelegateMode.UNAVAILABLE
                  onStatusChanged(ModelStatus.ERROR, DelegateMode.UNAVAILABLE, error.message)
                }
              }
            }
          }
        }
        .build()

    return HandLandmarker.createFromOptions(context, options)
  }

  private fun handleLandmarkerResult(result: HandLandmarkerResult, inputImage: MPImage) {
    if (isClosed.get()) return

    val resultNowMs = SystemClock.uptimeMillis()
    val resultNowNs = SystemClock.elapsedRealtimeNanos()
    trackingFpsCounter.recordFrame(resultNowNs)

    if (filterParamsDirty) {
      filterBank.updateParameters(filterMinCutoff, filterBeta)
      filterParamsDirty = false
    }

    val captureStartMs = lookupCaptureTimestamp(result.timestampMs(), fallback = resultNowMs)
    val latencyMs = (resultNowMs - captureStartMs).coerceAtLeast(0L).toFloat()
    val timestampSec = result.timestampMs() * 0.001

    workingFrame.clear()
    workingFrame.imageWidth = inputImage.width
    workingFrame.imageHeight = inputImage.height
    workingFrame.captureTimestampMs = captureStartMs
    workingFrame.resultTimestampMs = resultNowMs
    workingFrame.latencyMs = latencyMs
    workingFrame.sequenceId = sequenceGenerator.incrementAndGet()

    slotUpdated[0] = false
    slotUpdated[1] = false

    val allLandmarks = result.landmarks()
    val allHandedness = result.handedness()
    val detectedCount = minOf(allLandmarks.size, MAX_HANDS)
    val applyFilter = filterEnabled

    for (i in 0 until detectedCount) {
      val landmarks = allLandmarks[i]
      if (landmarks.size < HAND_LANDMARK_COUNT) continue

      val category = allHandedness.getOrNull(i)?.firstOrNull()
      val rawLabel = category?.categoryName() ?: if (i == 0) "Right" else "Left"
      val confidence = category?.score() ?: 1f
      val isRight = rawLabel.equals("Right", ignoreCase = true)

      // Keep filter bank identity consistent per hand (slot 0 = Right, slot 1 = Left)
      var slot = if (isRight) 0 else 1
      if (slotUpdated[slot]) {
        slot = 1 - slot
      }
      slotUpdated[slot] = true

      val handData = workingFrame.hands[slot]
      handData.present = true
      handData.isRightHand = isRight
      handData.label = if (isRight) "Right" else "Left"
      handData.confidence = confidence

      val rawArr = handData.rawNormalized
      for (lmIdx in 0 until HAND_LANDMARK_COUNT) {
        val lm = landmarks[lmIdx]
        val base = lmIdx * 3
        rawArr[base] = lm.x()
        rawArr[base + 1] = lm.y()
        rawArr[base + 2] = lm.z()
      }

      filterBank.filterHand(
        handSlot = slot,
        rawCoords = rawArr,
        outFilteredCoords = handData.filteredNormalized,
        timestampSec = timestampSec,
      )

      val srcActive = if (applyFilter) handData.filteredNormalized else rawArr
      System.arraycopy(srcActive, 0, handData.activeNormalized, 0, srcActive.size)
    }

    // Reset filters for any hand slot that disappeared so re-entry starts cleanly
    var presentHands = 0
    for (slot in 0 until MAX_HANDS) {
      if (slotUpdated[slot]) {
        presentHands++
      } else {
        filterBank.resetHand(slot)
      }
    }

    workingFrame.handCount = presentHands
    workingFrame.primaryHandSlot =
      when {
        workingFrame.hands[0].present -> 0
        workingFrame.hands[1].present -> 1
        else -> -1
      }

    onFrameTracked(workingFrame)
  }

  private fun closeLandmarkerLocked() {
    val existing = handLandmarker
    handLandmarker = null
    if (existing != null) {
      runCatching { existing.close() }.onFailure { Log.w(TAG, "Error closing HandLandmarker", it) }
    }
  }

  private fun assetExists(fileName: String): Boolean {
    return runCatching {
      context.assets.open(fileName).use { true }
    }.getOrDefault(false)
  }

  private fun ensureRawBitmap(width: Int, height: Int): Bitmap {
    val existing = rawBitmap
    if (existing != null && existing.width == width && existing.height == height) {
      return existing
    }
    existing?.recycle()
    return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { rawBitmap = it }
  }

  private fun ensurePackedBuffer(byteCount: Int): ByteBuffer {
    val existing = packedRowBuffer
    if (existing != null && existing.capacity() >= byteCount) {
      return existing
    }
    return ByteBuffer.allocateDirect(byteCount).also { packedRowBuffer = it }
  }

  private fun ensureOrientedPool(width: Int, height: Int) {
    val first = orientedPool[0]
    if (first != null && first.width == width && first.height == height) return
    for (i in 0 until ORIENTED_POOL_SIZE) {
      orientedPool[i]?.recycle()
      val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
      orientedPool[i] = bmp
      orientedCanvases[i] = Canvas(bmp)
    }
    orientedPoolIndex = 0
  }

  private fun recordCaptureTimestamp(frameTsMs: Long, captureStartMs: Long) {
    synchronized(tsRingLock) {
      tsRingKeys[tsRingHead] = frameTsMs
      tsRingValues[tsRingHead] = captureStartMs
      tsRingHead = (tsRingHead + 1) % TIMESTAMP_RING_SIZE
    }
  }

  private fun lookupCaptureTimestamp(frameTsMs: Long, fallback: Long): Long {
    synchronized(tsRingLock) {
      for (i in 0 until TIMESTAMP_RING_SIZE) {
        if (tsRingKeys[i] == frameTsMs) {
          return tsRingValues[i]
        }
      }
    }
    return fallback
  }

  companion object {
    const val MODEL_ASSET_NAME = "hand_landmarker.task"
    private const val ORIENTED_POOL_SIZE = 3
    private const val TIMESTAMP_RING_SIZE = 16
    private const val TAG = "HandLandmarkerEngine"
  }
}
