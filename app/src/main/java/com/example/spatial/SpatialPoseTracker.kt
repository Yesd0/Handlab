package com.example.spatial

import android.content.Context
import android.graphics.Bitmap
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import com.example.ai.VisualInertialOdometryNet
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Full 6DoF Real-World Spatial Pose Tracker fusing:
 * 1. Rotation Vector / Game Rotation Vector -> gimbal-safe 3D yaw & pitch
 * 2. Linear Acceleration + Gyroscope -> real translational motion & rotation compensation
 * 3. Step Detector -> metric footstep impulses along heading when walking around / behind screens
 * 4. [VisualInertialOdometryNet] -> tiny on-device optical-flow + neural ZUPT stationary gate
 *
 * Strictly zero heap allocations inside [onSensorChanged] and [onCameraFrameForOdometry].
 */
class SpatialPoseTracker(context: Context) : SensorEventListener {
  private val sensorManager =
    context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager

  private val rotationSensor: Sensor? =
    sensorManager?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
      ?: sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
  private val linearAccelSensor: Sensor? =
    sensorManager?.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
  private val gyroSensor: Sensor? =
    sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
  private val stepSensor: Sensor? =
    sensorManager?.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)

  val vioNet = VisualInertialOdometryNet()

  private val rotationMatrix = FloatArray(9)
  private val remappedMatrix = FloatArray(9)

  private var isRegistered = false
  private var hasInitialReading = false
  private var referenceYawDeg = 0f
  private var referencePitchDeg = 0f
  private var rawYawDeg = 0f
  private var rawPitchDeg = 0f

  // Live IMU rates for VIO fusion
  @Volatile private var gyroXRadSec = 0f
  @Volatile private var gyroYRadSec = 0f
  @Volatile private var linearAccelMag = 0f
  private var lastAccelNs = 0L
  private var lastVioFrameNs = 0L

  // Estimated world velocity (m/s)
  private var velWorldX = 0f
  private var velWorldY = 0f
  private var velWorldZ = 0f

  // 6DoF World Pose (Right-handed meters: +X right, +Y up, +Z forward)
  @Volatile var camX: Float = 0f
    private set
  @Volatile var camY: Float = 0f
    private set
  @Volatile var camZ: Float = 0f
    private set
  @Volatile var yawDeg: Float = 0f
    private set
  @Volatile var pitchDeg: Float = 0f
    private set
  @Volatile var isSensorAvailable: Boolean = rotationSensor != null
    private set

  fun start() {
    if (isRegistered || sensorManager == null) return
    rotationSensor?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    linearAccelSensor?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    gyroSensor?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    stepSensor?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    isRegistered = true
  }

  fun stop() {
    if (!isRegistered || sensorManager == null) return
    sensorManager.unregisterListener(this)
    isRegistered = false
  }

  /**
   * Resets the 6DoF world origin (0, 0, 0) and forward heading (0°, 0°) to the user's current spot.
   */
  fun recenter() {
    referenceYawDeg = rawYawDeg
    referencePitchDeg = rawPitchDeg
    yawDeg = 0f
    pitchDeg = 0f
    camX = 0f
    camY = 0f
    camZ = 0f
    velWorldX = 0f
    velWorldY = 0f
    velWorldZ = 0f
    vioNet.reset()
  }

  /**
   * Manually nudges 6DoF camera position (useful for testing/calibration without walking).
   */
  fun nudgePositionLocal(forwardMeters: Float, rightMeters: Float) {
    val yawRad = Math.toRadians(yawDeg.toDouble())
    val sinY = sin(yawRad).toFloat()
    val cosY = cos(yawRad).toFloat()
    camX = (camX + sinY * forwardMeters + cosY * rightMeters).coerceIn(-MAX_WORLD_RADIUS, MAX_WORLD_RADIUS)
    camZ = (camZ + cosY * forwardMeters - sinY * rightMeters).coerceIn(-MAX_WORLD_RADIUS, MAX_WORLD_RADIUS)
  }

  /**
   * Feeds live camera frames into the tiny on-device [VisualInertialOdometryNet] and integrates
   * rotation-compensated visual velocity into the 6DoF world position.
   */
  fun onCameraFrameForOdometry(orientedBitmap: Bitmap, isFrontCamera: Boolean) {
    val nowNs = SystemClock.elapsedRealtimeNanos()
    val dtSec =
      if (lastVioFrameNs == 0L) {
        1f / 30f
      } else {
        ((nowNs - lastVioFrameNs) * 1e-9).toFloat().coerceIn(0.015f, 0.25f)
      }
    lastVioFrameNs = nowNs

    vioNet.processFrame(
      bitmap = orientedBitmap,
      dtSec = dtSec,
      gyroXRadSec = gyroXRadSec,
      gyroYRadSec = gyroYRadSec,
      linearAccelMag = linearAccelMag,
      isFrontCamera = isFrontCamera,
    )

    val lvX = vioNet.localVelX
    val lvY = vioNet.localVelY
    val lvZ = vioNet.localVelZ
    if (abs(lvX) < 0.01f && abs(lvY) < 0.01f && abs(lvZ) < 0.01f) return

    val yawRad = Math.toRadians(yawDeg.toDouble())
    val sinY = sin(yawRad).toFloat()
    val cosY = cos(yawRad).toFloat()

    // Transform camera-local velocity into world space
    val wx = lvX * cosY + lvZ * sinY
    val wz = -lvX * sinY + lvZ * cosY

    camX = (camX + wx * dtSec).coerceIn(-MAX_WORLD_RADIUS, MAX_WORLD_RADIUS)
    camY = (camY + lvY * dtSec * 0.4f).coerceIn(-1.2f, 1.2f)
    camZ = (camZ + wz * dtSec).coerceIn(-MAX_WORLD_RADIUS, MAX_WORLD_RADIUS)
  }

  override fun onSensorChanged(event: SensorEvent) {
    when (event.sensor.type) {
      Sensor.TYPE_GAME_ROTATION_VECTOR,
      Sensor.TYPE_ROTATION_VECTOR -> handleRotationVector(event)
      Sensor.TYPE_GYROSCOPE -> {
        gyroXRadSec = event.values[0]
        gyroYRadSec = event.values[1]
      }
      Sensor.TYPE_LINEAR_ACCELERATION -> handleLinearAcceleration(event)
      Sensor.TYPE_STEP_DETECTOR -> handleStepImpulse()
    }
  }

  private fun handleRotationVector(event: SensorEvent) {
    SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
    SensorManager.remapCoordinateSystem(
      rotationMatrix,
      SensorManager.AXIS_X,
      SensorManager.AXIS_Z,
      remappedMatrix,
    )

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

    val deltaYaw = SpatialProjectionMath.shortestAngleDeltaDeg(targetYaw, yawDeg)
    yawDeg = SpatialProjectionMath.wrapAngleDeg(yawDeg + deltaYaw * SMOOTH_ALPHA)
    pitchDeg += (targetPitch - pitchDeg) * SMOOTH_ALPHA
  }

  private fun handleLinearAcceleration(event: SensorEvent) {
    val ax = event.values[0]
    val ay = event.values[1]
    val az = event.values[2]
    val mag = sqrt(ax * ax + ay * ay + az * az)
    linearAccelMag = mag

    val nowNs = event.timestamp
    if (lastAccelNs == 0L) {
      lastAccelNs = nowNs
      return
    }
    val dt = ((nowNs - lastAccelNs) * 1e-9).toFloat().coerceIn(0.002f, 0.1f)
    lastAccelNs = nowNs

    // Only integrate deliberate physical translation impulses above noise floor;
    // heavy velocity damping (ZUPT) prevents unbounded IMU drift when standing still.
    val gyroMag = sqrt(gyroXRadSec * gyroXRadSec + gyroYRadSec * gyroYRadSec)
    if (mag > 0.35f && gyroMag < 1.2f) {
      // Device -Z points forward along camera optical axis when held upright
      val localForwardAccel = (-az).coerceIn(-4f, 4f)
      val localRightAccel = ax.coerceIn(-4f, 4f)

      val yawRad = Math.toRadians(yawDeg.toDouble())
      val sinY = sin(yawRad).toFloat()
      val cosY = cos(yawRad).toFloat()

      val worldAx = localRightAccel * cosY + localForwardAccel * sinY
      val worldAz = -localRightAccel * sinY + localForwardAccel * cosY

      velWorldX = (velWorldX + worldAx * dt * ACCEL_GAIN).coerceIn(-1.6f, 1.6f)
      velWorldZ = (velWorldZ + worldAz * dt * ACCEL_GAIN).coerceIn(-1.6f, 1.6f)
    }

    // Exponential ZUPT decay so velocity settles cleanly to zero when user stops stepping
    val damping = if (mag < 0.28f) 0.72f else 0.90f
    velWorldX *= damping
    velWorldY *= damping
    velWorldZ *= damping

    if (abs(velWorldX) > 0.015f || abs(velWorldZ) > 0.015f) {
      camX = (camX + velWorldX * dt).coerceIn(-MAX_WORLD_RADIUS, MAX_WORLD_RADIUS)
      camZ = (camZ + velWorldZ * dt).coerceIn(-MAX_WORLD_RADIUS, MAX_WORLD_RADIUS)
    }
  }

  private fun handleStepImpulse() {
    // Physical footstep: advance along current walking direction (forward or backward per VIO sign)
    val directionSign = if (vioNet.localVelZ < -0.10f) -1f else 1f
    val stepMeters = STEP_LENGTH_METERS * directionSign
    val yawRad = Math.toRadians(yawDeg.toDouble())
    camX = (camX + sin(yawRad).toFloat() * stepMeters).coerceIn(-MAX_WORLD_RADIUS, MAX_WORLD_RADIUS)
    camZ = (camZ + cos(yawRad).toFloat() * stepMeters).coerceIn(-MAX_WORLD_RADIUS, MAX_WORLD_RADIUS)
  }

  override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

  private companion object {
    const val SMOOTH_ALPHA = 0.28f
    const val ACCEL_GAIN = 0.42f
    const val STEP_LENGTH_METERS = 0.55f
    const val MAX_WORLD_RADIUS = 12.0f
  }
}
