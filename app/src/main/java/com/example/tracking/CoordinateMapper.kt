package com.example.tracking

import kotlin.math.max

/**
 * Maps normalized [0..1] landmarks from oriented camera analysis space into Compose viewport
 * pixel coordinates matching CameraX [androidx.camera.view.PreviewView.ScaleType.FILL_CENTER].
 *
 * Strictly zero allocations on the hot path.
 */
object CoordinateMapper {

  /**
   * Maps a single normalized X coordinate under FILL_CENTER crop/scale.
   */
  fun mapX(
    normX: Float,
    imageWidth: Int,
    imageHeight: Int,
    viewWidth: Float,
    viewHeight: Float,
  ): Float {
    if (imageWidth <= 0 || imageHeight <= 0 || viewWidth <= 0f || viewHeight <= 0f) return 0f
    val scale = max(viewWidth / imageWidth.toFloat(), viewHeight / imageHeight.toFloat())
    val scaledWidth = imageWidth * scale
    val offsetX = (viewWidth - scaledWidth) * 0.5f
    return normX * scaledWidth + offsetX
  }

  /**
   * Maps a single normalized Y coordinate under FILL_CENTER crop/scale.
   */
  fun mapY(
    normY: Float,
    imageWidth: Int,
    imageHeight: Int,
    viewWidth: Float,
    viewHeight: Float,
  ): Float {
    if (imageWidth <= 0 || imageHeight <= 0 || viewWidth <= 0f || viewHeight <= 0f) return 0f
    val scale = max(viewWidth / imageWidth.toFloat(), viewHeight / imageHeight.toFloat())
    val scaledHeight = imageHeight * scale
    val offsetY = (viewHeight - scaledHeight) * 0.5f
    return normY * scaledHeight + offsetY
  }

  /**
   * Maps all 21 landmarks from flat [x, y, z, ...] normalized array into flat [x, y, ...]
   * screen pixel coordinates using exact FILL_CENTER crop/scale math.
   */
  fun mapAllLandmarks(
    normalizedXYZ: FloatArray,
    outScreenXY: FloatArray,
    imageWidth: Int,
    imageHeight: Int,
    viewWidth: Float,
    viewHeight: Float,
  ) {
    if (imageWidth <= 0 || imageHeight <= 0 || viewWidth <= 0f || viewHeight <= 0f) return
    val scale = max(viewWidth / imageWidth.toFloat(), viewHeight / imageHeight.toFloat())
    val scaledWidth = imageWidth * scale
    val scaledHeight = imageHeight * scale
    val offsetX = (viewWidth - scaledWidth) * 0.5f
    val offsetY = (viewHeight - scaledHeight) * 0.5f

    for (i in 0 until HAND_LANDMARK_COUNT) {
      val srcBase = i * 3
      val dstBase = i * 2
      outScreenXY[dstBase] = normalizedXYZ[srcBase] * scaledWidth + offsetX
      outScreenXY[dstBase + 1] = normalizedXYZ[srcBase + 1] * scaledHeight + offsetY
    }
  }
}
