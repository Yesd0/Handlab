package com.example.spatial

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

enum class GlassStyle(val displayLabel: String) {
  LIQUID_GLASS("Liquid Glass"),
  CRYSTAL_CLEAR("Crystal Clear"),
  OBSIDIAN("Obsidian"),
}

enum class SpatialAppType(val defaultTitle: String) {
  YOUTUBE("YouTube"),
  BROWSER("Desktop Web"),
  NOTES("Spatial Notes"),
  SETTINGS("Settings"),
}

data class SpatialRoom(
  val id: String,
  val name: String,
)

/**
 * A real-world 6DoF 3D-anchored floating display belonging to a [roomId].
 *
 * Right-handed world coordinates in meters:
 * - +X = right, +Y = up, +Z = forward (initial heading)
 * - [facingYawDeg] is the heading the user was facing when placing the screen
 *   (so the screen's front normal points along (-sin(facingYaw), 0, -cos(facingYaw))).
 * - Walking past the screen and looking back yields [ProjectedWindowTransform.isViewingBack] == true!
 */
data class SpatialWindowState(
  val id: String,
  val appType: SpatialAppType,
  val title: String,
  val roomId: String,
  val worldX: Float = 0f,
  val worldY: Float = 0f,
  val worldZ: Float = DEFAULT_SPAWN_DEPTH_METERS,
  val facingYawDeg: Float = 0f,
  val widthDp: Float = 380f,
  val heightDp: Float = 240f,
  val isWorldLocked: Boolean = true,
  val zIndex: Float = 1f,
  val url: String = "",
  val noteText: String = "",
) {
  companion object {
    const val DEFAULT_SPAWN_DEPTH_METERS = 2.25f
    const val MIN_DEPTH_METERS = 0.85f
    const val MAX_DEPTH_METERS = 5.50f
  }
}

/**
 * True 6DoF perspective projection of one floating 3D screen at the current camera pose.
 */
data class ProjectedWindowTransform(
  val windowId: String,
  val isVisibleInFront: Boolean,
  val isViewingBack: Boolean,
  val centerX: Float,
  val centerY: Float,
  val widthPx: Float,
  val heightPx: Float,
  val scale: Float,
  val rotationYDeg: Float,
  val rotationXDeg: Float,
  val deltaYawDeg: Float,
  val deltaPitchDeg: Float,
  val distanceMeters: Float,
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
 * True 6DoF perspective projection engine supporting:
 * - Real-world fixed (worldX, worldY, worldZ) anchoring
 * - Moving backward / forward (perspective shrinking & growing)
 * - Walking around and BEHIND a floating 3D screen (back-face detection + real surface angle)
 * - 3D glass thickness parallax and natural Desktop Mode framing
 */
object SpatialProjectionMath {
  private const val HORIZONTAL_FOV_DEG = 62.0
  private const val REFERENCE_DEPTH_METERS = 1.95f

  fun shortestAngleDeltaDeg(targetDeg: Float, currentDeg: Float): Float {
    var diff = (targetDeg - currentDeg) % 360f
    if (diff > 180f) diff -= 360f
    if (diff < -180f) diff += 360f
    return diff
  }

  fun wrapAngleDeg(deg: Float): Float {
    var a = deg % 360f
    if (a > 180f) a -= 360f
    if (a <= -180f) a += 360f
    return a
  }

  /**
   * Computes a comfortable world-space spawn position [depthMeters] in front of the current camera pose.
   */
  fun spawnPositionAhead(
    camX: Float,
    camY: Float,
    camZ: Float,
    camYawDeg: Float,
    camPitchDeg: Float,
    depthMeters: Float = SpatialWindowState.DEFAULT_SPAWN_DEPTH_METERS,
    outXYZ: FloatArray,
  ) {
    val yawRad = Math.toRadians(camYawDeg.toDouble())
    val pitchRad = Math.toRadians(camPitchDeg.coerceIn(-30f, 30f).toDouble())
    val cosP = cos(pitchRad)
    val fwdX = (sin(yawRad) * cosP).toFloat()
    val fwdY = (-sin(pitchRad)).toFloat()
    val fwdZ = (cos(yawRad) * cosP).toFloat()

    outXYZ[0] = camX + fwdX * depthMeters
    outXYZ[1] = camY + fwdY * depthMeters
    outXYZ[2] = camZ + fwdZ * depthMeters
  }

  /**
   * Projects a 6DoF [SpatialWindowState] relative to the camera's world position & orientation.
   */
  fun projectWindow6DoF(
    window: SpatialWindowState,
    camX: Float,
    camY: Float,
    camZ: Float,
    camYawDeg: Float,
    camPitchDeg: Float,
    spatial3dEnabled: Boolean,
    viewWidthPx: Float,
    viewHeightPx: Float,
    density: Float,
  ): ProjectedWindowTransform {
    val rawWidthPx = window.widthDp * density
    val rawHeightPx = window.heightDp * density

    // Follow-mode fallback (window stays centered at comfortable depth in front of viewer)
    if (!spatial3dEnabled || !window.isWorldLocked) {
      val followDepth = window.worldZ.coerceIn(1.2f, 3.6f)
      val baseScale = (REFERENCE_DEPTH_METERS / followDepth).coerceIn(0.55f, 1.15f)
      return ProjectedWindowTransform(
        windowId = window.id,
        isVisibleInFront = true,
        isViewingBack = false,
        centerX = viewWidthPx * 0.5f + window.worldX * 260f,
        centerY = viewHeightPx * 0.5f - window.worldY * 260f,
        widthPx = rawWidthPx,
        heightPx = rawHeightPx,
        scale = baseScale,
        rotationYDeg = (-window.worldX * 16f).coerceIn(-24f, 24f),
        rotationXDeg = (-window.worldY * 14f).coerceIn(-18f, 18f),
        deltaYawDeg = 0f,
        deltaPitchDeg = 0f,
        distanceMeters = followDepth,
        alpha = 1f,
      )
    }

    // 1. Vector from camera to floating screen in 3D world space (meters)
    val rx = window.worldX - camX
    val ry = window.worldY - camY
    val rz = window.worldZ - camZ
    val distMeters = sqrt(rx * rx + ry * ry + rz * rz)

    // 2. Transform relative world vector into camera space via inverse yaw & pitch rotation
    val yawRad = Math.toRadians(camYawDeg.toDouble())
    val pitchRad = Math.toRadians(camPitchDeg.toDouble())
    val cosY = cos(yawRad).toFloat()
    val sinY = sin(yawRad).toFloat()
    val cosP = cos(pitchRad).toFloat()
    val sinP = sin(pitchRad).toFloat()

    // Rotate by -camYaw around Y
    val x1 = rx * cosY - rz * sinY
    val z1 = rx * sinY + rz * cosY
    // Rotate by -camPitch around X (+pitch looks downward, so camera +Y tilts toward +Z)
    val yCam = ry * cosP + z1 * sinP
    val zCam = -ry * sinP + z1 * cosP
    val xCam = x1

    // Angular direction to window relative to camera forward axis (for edge radar even when behind)
    val deltaYawDeg = Math.toDegrees(atan2(xCam.toDouble(), zCam.toDouble())).toFloat()
    val deltaPitchDeg =
      Math.toDegrees(atan2((-yCam).toDouble(), maxOf(0.05, sqrt((xCam * xCam + zCam * zCam).toDouble())))).toFloat()

    // Cull if window is behind the camera plane or too close to near-clip (< 0.35m)
    if (zCam <= 0.35f || abs(deltaYawDeg) > 78f || abs(deltaPitchDeg) > 68f) {
      return ProjectedWindowTransform(
        windowId = window.id,
        isVisibleInFront = false,
        isViewingBack = false,
        centerX = if (deltaYawDeg >= 0f) viewWidthPx + rawWidthPx else -rawWidthPx,
        centerY = viewHeightPx * 0.5f,
        widthPx = rawWidthPx,
        heightPx = rawHeightPx,
        scale = 0.7f,
        rotationYDeg = 0f,
        rotationXDeg = 0f,
        deltaYawDeg = deltaYawDeg,
        deltaPitchDeg = deltaPitchDeg,
        distanceMeters = distMeters,
        alpha = 0f,
      )
    }

    // 3. True pinhole perspective projection onto screen pixels
    val halfFovRad = Math.toRadians(HORIZONTAL_FOV_DEG * 0.5)
    val focalPx = (maxOf(viewWidthPx, 1f) * 0.5 / tan(halfFovRad)).toFloat()

    val centerX = viewWidthPx * 0.5f + (xCam / zCam) * focalPx
    val centerY = viewHeightPx * 0.5f - (yCam / zCam) * focalPx

    // Distance-driven perspective scale: stepping back shrinks screen, stepping forward enlarges it
    val perspectiveScale = (REFERENCE_DEPTH_METERS / zCam).coerceIn(0.32f, 1.85f)

    // 4. Back-face detection: check whether camera is in front of or BEHIND the fixed 3D screen!
    // Front normal points back toward placement side: (-sin(facingYaw), 0, -cos(facingYaw))
    val faceRad = Math.toRadians(window.facingYawDeg.toDouble())
    val normX = (-sin(faceRad)).toFloat()
    val normZ = (-cos(faceRad)).toFloat()
    // Vector from screen -> camera is (-rx, -ry, -rz)
    val dotFront = normX * (-rx) + normZ * (-rz)
    val isViewingBack = dotFront < -0.08f

    // 5. True 3D surface angle relative to viewer (creates unmistakable 3D perspective tilt!)
    val relSurfaceYaw =
      if (isViewingBack) {
        val backYaw = wrapAngleDeg(window.facingYawDeg + 180f)
        shortestAngleDeltaDeg(backYaw, camYawDeg)
      } else {
        shortestAngleDeltaDeg(window.facingYawDeg, camYawDeg)
      }
    // Combine camera-heading obliquity with off-axis perspective parallax
    val rotY = (-(relSurfaceYaw * 0.85f) - (deltaYawDeg * 0.30f)).coerceIn(-56f, 56f)
    val rotX = ((deltaPitchDeg * 0.55f) - (camPitchDeg * 0.25f)).coerceIn(-34f, 34f)

    // Smooth frustum edge fade
    val edgeFade =
      (1f - ((abs(deltaYawDeg) - 62f).coerceAtLeast(0f) / 16f)).coerceIn(0f, 1f)
    val nearFade = ((zCam - 0.35f) / 0.25f).coerceIn(0f, 1f)

    return ProjectedWindowTransform(
      windowId = window.id,
      isVisibleInFront = true,
      isViewingBack = isViewingBack,
      centerX = centerX,
      centerY = centerY,
      widthPx = rawWidthPx,
      heightPx = rawHeightPx,
      scale = perspectiveScale,
      rotationYDeg = rotY,
      rotationXDeg = rotX,
      deltaYawDeg = deltaYawDeg,
      deltaPitchDeg = deltaPitchDeg,
      distanceMeters = distMeters,
      alpha = edgeFade * nearFade,
    )
  }

  /**
   * Moves a 3D world-locked window parallel to the camera's current image plane when dragged
   * across screen pixels, keeping its physical depth in the room natural.
   */
  fun screenDragToWorldDelta(
    deltaXPx: Float,
    deltaYPx: Float,
    distanceMeters: Float,
    camYawDeg: Float,
    viewWidthPx: Float,
    outWorldDeltaXYZ: FloatArray,
  ) {
    val halfFovRad = Math.toRadians(HORIZONTAL_FOV_DEG * 0.5)
    val focalPx = (maxOf(viewWidthPx, 1f) * 0.5 / tan(halfFovRad)).toFloat()
    val safeDist = distanceMeters.coerceIn(0.8f, 5.0f)

    val localDx = (deltaXPx / focalPx) * safeDist
    val localDy = -(deltaYPx / focalPx) * safeDist

    val yawRad = Math.toRadians(camYawDeg.toDouble())
    val cosY = cos(yawRad).toFloat()
    val sinY = sin(yawRad).toFloat()

    // Camera right vector in world space is (cosY, 0, -sinY)
    outWorldDeltaXYZ[0] = localDx * cosY
    outWorldDeltaXYZ[1] = localDy
    outWorldDeltaXYZ[2] = -localDx * sinY
  }

  fun specularOffsetFraction(rotationYDeg: Float): Float {
    return (sin(Math.toRadians(rotationYDeg.toDouble())).toFloat() * 0.55f).coerceIn(-0.55f, 0.55f)
  }
}
