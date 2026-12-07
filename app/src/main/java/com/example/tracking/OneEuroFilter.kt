package com.example.tracking

import kotlin.math.PI
import kotlin.math.abs

/**
 * One Euro Filter (Casiez, Roussel & Vogel, CHI 2012).
 *
 * Adapts cutoff frequency dynamically to signal velocity:
 * - At low speed, cutoff approaches [minCutoff] for rock-solid jitter suppression.
 * - At high speed, cutoff increases proportionally to [beta] * |dx/dt| for minimal lag.
 *
 * Strictly zero heap allocations during [filter].
 */
class OneEuroFilter(
  var minCutoff: Float = 1.2f,
  var beta: Float = 0.08f,
  var dCutoff: Float = 1.0f,
) {
  private var initialized = false
  private var prevTimestampSec = 0.0
  private var prevX = 0f
  private var prevDx = 0f

  fun reset() {
    initialized = false
    prevTimestampSec = 0.0
    prevX = 0f
    prevDx = 0f
  }

  fun filter(value: Float, timestampSec: Double): Float {
    if (!initialized) {
      initialized = true
      prevTimestampSec = timestampSec
      prevX = value
      prevDx = 0f
      return value
    }

    val dt = (timestampSec - prevTimestampSec).toFloat()
    // Guard against non-monotonic timestamps or long tracking gaps (> 500ms)
    if (dt <= 1e-5f) {
      return prevX
    }
    if (dt > 0.5f) {
      prevTimestampSec = timestampSec
      prevX = value
      prevDx = 0f
      return value
    }

    prevTimestampSec = timestampSec

    // Estimate and smooth the signal derivative
    val rawDx = (value - prevX) / dt
    val alphaD = smoothingFactor(dt, dCutoff)
    val filteredDx = exponentialSmooth(alphaD, rawDx, prevDx)
    prevDx = filteredDx

    // Dynamically raise cutoff when hand moves quickly
    val safeMinCutoff = if (minCutoff < 0.01f) 0.01f else minCutoff
    val safeBeta = if (beta < 0f) 0f else beta
    val adaptiveCutoff = safeMinCutoff + safeBeta * abs(filteredDx)
    val alphaX = smoothingFactor(dt, adaptiveCutoff)
    val filteredX = exponentialSmooth(alphaX, value, prevX)
    prevX = filteredX

    return filteredX
  }

  private fun smoothingFactor(dt: Float, cutoffHz: Float): Float {
    val safeCutoff = if (cutoffHz < 0.001f) 0.001f else cutoffHz
    val tau = (1.0 / (2.0 * PI * safeCutoff)).toFloat()
    return 1.0f / (1.0f + tau / dt)
  }

  private fun exponentialSmooth(alpha: Float, current: Float, previous: Float): Float {
    return alpha * current + (1.0f - alpha) * previous
  }
}

/**
 * Pre-allocated bank of 2 hands x 21 landmarks x 3 coordinates (126 OneEuroFilters).
 * Zero allocations per frame.
 */
class HandLandmarkFilterBank(
  minCutoff: Float = 1.2f,
  beta: Float = 0.08f,
) {
  private val filters: Array<Array<OneEuroFilter>> =
    Array(MAX_HANDS) {
      Array(HAND_LANDMARK_COUNT * 3) {
        OneEuroFilter(minCutoff = minCutoff, beta = beta, dCutoff = 1.0f)
      }
    }

  fun updateParameters(minCutoff: Float, beta: Float) {
    for (h in 0 until MAX_HANDS) {
      val handFilters = filters[h]
      for (i in handFilters.indices) {
        handFilters[i].minCutoff = minCutoff
        handFilters[i].beta = beta
      }
    }
  }

  fun filterHand(
    handSlot: Int,
    rawCoords: FloatArray,
    outFilteredCoords: FloatArray,
    timestampSec: Double,
  ) {
    val handFilters = filters[handSlot]
    val count = HAND_LANDMARK_COUNT * 3
    for (i in 0 until count) {
      outFilteredCoords[i] = handFilters[i].filter(rawCoords[i], timestampSec)
    }
  }

  fun resetHand(handSlot: Int) {
    val handFilters = filters[handSlot]
    for (i in handFilters.indices) {
      handFilters[i].reset()
    }
  }

  fun resetAll() {
    for (h in 0 until MAX_HANDS) {
      resetHand(h)
    }
  }
}
