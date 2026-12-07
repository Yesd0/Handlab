package com.example.camera

import android.content.Context
import android.os.SystemClock
import android.util.Log
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.example.tracking.RollingFpsCounter
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lifecycle-safe CameraX pipeline controller.
 *
 * - Full-screen Preview (FILL_CENTER) + RGBA_8888 ImageAnalysis (~720p, STRATEGY_KEEP_ONLY_LATEST).
 * - Dedicated single-thread camera analysis executor ("handlab-camera").
 * - Configurable tracking FPS cap (default 30 fps) to keep device thermals low.
 * - Strictly closes every [ImageProxy] in a finally block to prevent buffer starvation or leaks.
 */
class CameraController(
  private val context: Context,
  private val onFrameForTracking: (imageProxy: ImageProxy, isFrontCamera: Boolean) -> Unit,
  private val onCameraError: (String) -> Unit,
) {
  private val analysisExecutor: ExecutorService =
    Executors.newSingleThreadExecutor { runnable ->
      Thread(runnable, "handlab-camera").apply { priority = Thread.NORM_PRIORITY }
    }

  private val cameraFpsCounter = RollingFpsCounter(windowSize = 30)
  private val released = AtomicBoolean(false)

  private var cameraProvider: ProcessCameraProvider? = null
  private var lastDispatchedTrackingNs: Long = 0L

  @Volatile private var trackingFpsCap: Int = 30
  @Volatile private var isFrontCamera: Boolean = true

  val cameraFps: Float
    get() = cameraFpsCounter.decayIfStale(SystemClock.elapsedRealtimeNanos())

  fun setTrackingFpsCap(fpsCap: Int) {
    trackingFpsCap = fpsCap.coerceIn(10, 60)
  }

  fun bind(
    lifecycleOwner: LifecycleOwner,
    previewView: PreviewView,
    useFrontCamera: Boolean,
  ) {
    if (released.get()) return
    isFrontCamera = useFrontCamera
    previewView.scaleType = PreviewView.ScaleType.FILL_CENTER
    previewView.implementationMode = PreviewView.ImplementationMode.PERFORMANCE

    val providerFuture = ProcessCameraProvider.getInstance(context)
    providerFuture.addListener(
      {
        if (released.get()) return@addListener
        try {
          val provider = providerFuture.get()
          cameraProvider = provider

          val preferredSelector =
            if (useFrontCamera) {
              CameraSelector.DEFAULT_FRONT_CAMERA
            } else {
              CameraSelector.DEFAULT_BACK_CAMERA
            }

          val resolvedSelector =
            when {
              provider.hasCamera(preferredSelector) -> preferredSelector
              provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) -> {
                isFrontCamera = false
                CameraSelector.DEFAULT_BACK_CAMERA
              }
              provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) -> {
                isFrontCamera = true
                CameraSelector.DEFAULT_FRONT_CAMERA
              }
              else -> {
                onCameraError("No camera available on this device.")
                return@addListener
              }
            }

          val resolutionSelector =
            ResolutionSelector.Builder()
              .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
              .setResolutionStrategy(
                ResolutionStrategy(
                  Size(TARGET_ANALYSIS_WIDTH, TARGET_ANALYSIS_HEIGHT),
                  ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                )
              )
              .build()

          val preview =
            Preview.Builder()
              .setResolutionSelector(resolutionSelector)
              .build()
              .also { it.surfaceProvider = previewView.surfaceProvider }

          val imageAnalysis =
            ImageAnalysis.Builder()
              .setResolutionSelector(resolutionSelector)
              .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
              .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
              .build()
              .also { analysis ->
                analysis.setAnalyzer(analysisExecutor) { imageProxy ->
                  handleCameraFrame(imageProxy)
                }
              }

          provider.unbindAll()
          provider.bindToLifecycle(lifecycleOwner, resolvedSelector, preview, imageAnalysis)
          cameraFpsCounter.reset()
          lastDispatchedTrackingNs = 0L
        } catch (t: Throwable) {
          Log.e(TAG, "Failed to bind CameraX use cases", t)
          onCameraError(t.message ?: "Camera initialization failed")
        }
      },
      ContextCompat.getMainExecutor(context),
    )
  }

  private fun handleCameraFrame(imageProxy: ImageProxy) {
    try {
      val nowNs = SystemClock.elapsedRealtimeNanos()
      cameraFpsCounter.recordFrame(nowNs)

      // Thermal protection: enforce configurable tracking FPS cap before touching pixels
      val cap = trackingFpsCap
      val minIntervalNs = 1_000_000_000L / cap
      if (nowNs - lastDispatchedTrackingNs >= minIntervalNs) {
        lastDispatchedTrackingNs = nowNs
        onFrameForTracking(imageProxy, isFrontCamera)
      }
    } catch (t: Throwable) {
      Log.e(TAG, "Error analyzing camera frame", t)
    } finally {
      // Critical: always release ImageProxy buffer immediately so CameraX never stalls
      imageProxy.close()
    }
  }

  fun unbind() {
    runCatching { cameraProvider?.unbindAll() }
  }

  fun release() {
    if (!released.compareAndSet(false, true)) return
    unbind()
    analysisExecutor.shutdown()
  }

  private companion object {
    const val TARGET_ANALYSIS_WIDTH = 1280
    const val TARGET_ANALYSIS_HEIGHT = 720
    const val TAG = "CameraController"
  }
}
