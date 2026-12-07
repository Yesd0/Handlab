package com.example.spatial

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.asin
import kotlin.math.atan2

/**
 * Real-time 3D device orientation tracker using Android's sensor-fused Rotation Vector
 * (gyroscope + accelerometer + magnetometer, falling back to Game Rotation Vector).
 *
 * Computes continuous, gimbal-safe camera yaw (azimuth around the room) and pitch (up/down tilt)
 * relative to a user-recenterable reference heading so floating screens stay anchored in 3D space.
 *
 * Strictly zero heap allocations inside [onSensorChanged].
 */
class SpatialPoseTracker(context: Context) : SensorEventListener {
  private val sensorManager =
    context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager

  private val rotationSensor: Sensor? =
    sensorManager?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
      ?: sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

  // Pre-allocated rotation matrices (zero per-event allocations)
  private val rotationMatrix = FloatArray(9)
  private val remappedMatrix = FloatArray(9)

  private var isRegistered = false
  private var hasInitialReading = false
  private var referenceYawDeg = 0f
  private var referencePitchDeg = 0f
  private var rawYawDeg = 0f
  private var rawPitchDeg = 0f

  @Volatile var yawDeg: Float = 0f
    private set
  @Volatile var pitchDeg: Float = 0f
    private set
  @Volatile var isSensorAvailable: Boolean = rotationSensor != null
    private set

  fun start() {
    if (isRegistered || sensorManager == null || rotationSensor == null) return
    isRegistered =
      sensorManager.registerListener(this, rotationSensor, SensorManager.SENSOR_DELAY_GAME)
  }

  fun stop() {
    if (!isRegistered || sensorManager == null) return
    sensorManager.unregisterListener(this)
    isRegistered = false
  }

  /**
   * Sets the phone's current physical pointing direction as (0° yaw, 0° pitch).
   */
  fun recenter() {
    referenceYawDeg = rawYawDeg
    referencePitchDeg = rawPitchDeg
    yawDeg = 0f
    pitchDeg = 0f
  }

  override fun onSensorChanged(event: SensorEvent) {
    SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)

    // Remap coordinates so phone held upright facing user/room measures clean forward-ray yaw & pitch
    SensorManager.remapCoordinateSystem(
      rotationMatrix,
      SensorManager.AXIS_X,
      SensorManager.AXIS_Z,
      remappedMatrix,
    )

    // Forward camera look vector (-Z in device space) in world ENU coordinates:
    // Column 2 of remappedMatrix is device +Z; camera optical axis points along -Z.
    val lookX = -remappedMatrix[2]
    val lookY = -remappedMatrix[5]
    val lookZ = -remappedMatrix[8]

    val currentYaw = Math.toDegrees(atan2(lookX.toDouble(), lookY.toDouble())).toFloat()
    val currentPitch = Math.toDegrees(asin(lookZ.coerceIn(-1f, 1f).toDouble())).toFloat()

    rawYawDeg = currentYaw
    rawPitchDeg = currentPitch

    if (!hasInitialReading) {
      hasInitialReading = true
      referenceYawDeg = currentYaw
      referencePitchDeg = currentPitch
      yawDeg = 0f
      pitchDeg = 0f
      return
    }

    val targetYaw = SpatialProjectionMath.shortestAngleDeltaDeg(currentYaw, referenceYawDeg)
    val targetPitch = -(currentPitch - referencePitchDeg).coerceIn(-75f, 75f)

    // Gentle low-pass smoothing to remove micro sensor noise while keeping 3D response crisp
    val deltaYaw = SpatialProjectionMath.shortestAngleDeltaDeg(targetYaw, yawDeg)
    yawDeg = SpatialProjectionMath.wrapAngleDeg(yawDeg + deltaYaw * SMOOTH_ALPHA)
    pitchDeg += (targetPitch - pitchDeg) * SMOOTH_ALPHA
  }

  override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

  private companion object {
    const val SMOOTH_ALPHA = 0.28f
  }
}
