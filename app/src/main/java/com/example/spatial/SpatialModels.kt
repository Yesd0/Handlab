package com.example.spatial

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

enum class GlassStyle(val displayLabel: String) {
  LIQUID_GLASS("Liquid Glass"),
  CRYSTAL_CLEAR("Crystal Clear"),
  OBSIDIAN("Obsidian"),
}

enum class SpatialAppType(val defaultTitle: String) {
  YOUTUBE("YouTube"),
  BROWSER("Spatial Web"),
  NOTES("Spatial Notes"),
  SETTINGS("Settings"),
}

data class SpatialRoom(
  val id: String,
  val name: String,
)

/**
 * A floating 3D-anchored spatial window belonging to a specific [roomId].
 *
 * When [isWorldLocked] is true, the window stays anchored in 3D spherical coordinates
 * ([anchorYawDeg], [anchorPitchDeg], [depthMeters]) relative to the room's heading,
 * so turning your device reveals other screens placed around the room in 3D perspective.
 */
data class SpatialWindowState(
  val id: String,
  val appType: SpatialAppType,
  val title: String,
  val roomId: String,
  val anchorYawDeg: Float = 0f,
  val anchorPitchDeg: Float = 0f,
  val depthMeters: Float = 1.35f,
  val widthDp: Float = 320f,
  val heightDp: Float = 260f,
  val isWorldLocked: Boolean = true,
  val zIndex: Float = 1f,
  val url: String = "",
  val noteText: String = "",
)

/**
 * Projected 2D + 3D perspective transform for one floating window at the current device orientation.
 */
data class ProjectedWindowTransform(
  val windowId: String,
  val isVisibleInFront: Boolean,
  val centerX: Float,
  val centerY: Float,
  val widthPx: Float,
  val heightPx: Float,
  val scale: Float,
  val rotationYDeg: Float,
  val rotationXDeg: Float,
  val deltaYawDeg: Float,
  val deltaPitchDeg: Float,
  val alpha: Float,
) {
  val left: Float
    get() = centerX - (widthPx * scale) * 0.5f
  val top: Float
    get() = centerY - (heightPx * scale) * 0.5f
  val right: Float
    get() = centerX + (widthPx * scale) * 0.5f
  val bottom: Float
    get() = centerY + (heightPx * scale) * 0.5f

  fun contains(px: Float, py: Float, slopPx: Float = 0f): Boolean {
    return isVisibleInFront &&
      px >= left - slopPx &&
      px <= right + slopPx &&
      py >= top - slopPx &&
      py <= bottom + slopPx
  }
}

/**
 * Pure 3D perspective projection math mapping spherical room anchors (yaw, pitch, depth)
 * to screen pixel coordinates and 3D surface tilt angles (rotationY, rotationX).
 */
object SpatialProjectionMath {
  private const val HORIZONTAL_FOV_DEG = 60.0
  private const val REFERENCE_DEPTH_METERS = 1.35f

  /**
   * Shortest signed angular delta (target - current) wrapped into [-180, 180] degrees.
   */
  fun shortestAngleDeltaDeg(targetDeg: Float, currentDeg: Float): Float {
    var diff = (targetDeg - currentDeg) % 360f
    if (diff > 180f) diff -= 360f
    if (diff < -180f) diff += 360f
    return diff
  }

  /**
   * Projects a [SpatialWindowState] from 3D room coordinates into viewport space using
   * pinhole perspective + natural 3D display surface tilt.
   */
  fun projectWindow(
    window: SpatialWindowState,
    cameraYawDeg: Float,
    cameraPitchDeg: Float,
    spatial3dEnabled: Boolean,
    viewWidthPx: Float,
    viewHeightPx: Float,
    density: Float,
  ): ProjectedWindowTransform {
    val rawWidthPx = window.widthDp * density
    val rawHeightPx = window.heightDp * density
    val safeDepth = window.depthMeters.coerceIn(0.75f, 2.6f)
    val depthScale = (REFERENCE_DEPTH_METERS / safeDepth).coerceIn(0.62f, 1.55f)

    val effectiveWorldLocked = spatial3dEnabled && window.isWorldLocked
    val deltaYaw =
      if (effectiveWorldLocked) {
        shortestAngleDeltaDeg(window.anchorYawDeg, cameraYawDeg)
      } else {
        window.anchorYawDeg
      }
    val deltaPitch =
      if (effectiveWorldLocked) {
        (window.anchorPitchDeg - cameraPitchDeg).coerceIn(-80f, 80f)
      } else {
        window.anchorPitchDeg
      }

    // Window is behind the viewer if outside +-76 deg cone
    if (abs(deltaYaw) > 76f || abs(deltaPitch) > 68f) {
      return ProjectedWindowTransform(
        windowId = window.id,
        isVisibleInFront = false,
        centerX = if (deltaYaw > 0f) viewWidthPx + rawWidthPx else -rawWidthPx,
        centerY = viewHeightPx * 0.5f,
        widthPx = rawWidthPx,
        heightPx = rawHeightPx,
        scale = depthScale,
        rotationYDeg = 0f,
        rotationXDeg = 0f,
        deltaYawDeg = deltaYaw,
        deltaPitchDeg = deltaPitch,
        alpha = 0f,
      )
    }

    val halfFovRad = Math.toRadians(HORIZONTAL_FOV_DEG * 0.5)
    val focalPx = (maxOf(viewWidthPx, 1f) * 0.5 / tan(halfFovRad)).toFloat()

    val yawRad = Math.toRadians(deltaYaw.toDouble())
    val pitchRad = Math.toRadians(deltaPitch.toDouble())

    // Perspective projection onto virtual display plane
    val projX = (tan(yawRad) * focalPx).toFloat()
    val projY = (tan(pitchRad) * focalPx / maxOf(0.55, cos(yawRad))).toFloat()

    val centerX = viewWidthPx * 0.5f + projX
    val centerY = viewHeightPx * 0.5f + projY

    // VisionOS-like 3D surface tilt as you pan across an anchored screen
    val rotY = (-deltaYaw * 0.55f).coerceIn(-34f, 34f)
    val rotX = (deltaPitch * 0.42f).coerceIn(-24f, 24f)

    // Gentle perspective foreshortening & edge fade near frustum boundary
    val edgeFade =
      (1f - ((abs(deltaYaw) - 58f).coerceAtLeast(0f) / 18f)).coerceIn(0f, 1f)
    val foreshorten = (0.90f + 0.10f * cos(yawRad).toFloat()).coerceIn(0.82f, 1f)

    return ProjectedWindowTransform(
      windowId = window.id,
      isVisibleInFront = true,
      centerX = centerX,
      centerY = centerY,
      widthPx = rawWidthPx,
      heightPx = rawHeightPx,
      scale = depthScale * foreshorten,
      rotationYDeg = rotY,
      rotationXDeg = rotX,
      deltaYawDeg = deltaYaw,
      deltaPitchDeg = deltaPitch,
      alpha = edgeFade,
    )
  }

  /**
   * Converts a screen-space pixel drag delta into spherical room angle deltas (dYawDeg, dPitchDeg)
   * so pinching and dragging a window bar smoothly repositions it in 3D space.
   */
  fun screenDeltaToAngleDelta(
    deltaXPx: Float,
    deltaYPx: Float,
    viewWidthPx: Float,
    outYawPitchDeg: FloatArray,
  ) {
    val halfFovRad = Math.toRadians(HORIZONTAL_FOV_DEG * 0.5)
    val focalPx = (maxOf(viewWidthPx, 1f) * 0.5 / tan(halfFovRad)).toFloat()
    val dYawRad = (deltaXPx / focalPx).toDouble()
    val dPitchRad = (deltaYPx / focalPx).toDouble()
    outYawPitchDeg[0] = Math.toDegrees(dYawRad).toFloat()
    outYawPitchDeg[1] = Math.toDegrees(dPitchRad).toFloat()
  }

  /**
   * Wraps any angle in degrees into (-180, 180].
   */
  fun wrapAngleDeg(deg: Float): Float {
    var a = deg % 360f
    if (a > 180f) a -= 360f
    if (a <= -180f) a += 360f
    return a
  }

  /**
   * Computes subtle parallax shift for specular glass reflections from tilt.
   */
  fun specularOffsetFraction(deltaYawDeg: Float): Float {
    return (sin(Math.toRadians(deltaYawDeg.toDouble())).toFloat() * 0.45f).coerceIn(-0.45f, 0.45f)
  }
}
