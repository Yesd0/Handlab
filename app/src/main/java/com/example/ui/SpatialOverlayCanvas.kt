package com.example.ui

import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.gesture.GestureState
import com.example.tracking.HAND_BONE_CONNECTIONS
import com.example.tracking.HAND_LANDMARK_COUNT
import com.example.tracking.HandLandmarkIndex
import com.example.tracking.MAX_HANDS
import com.example.ui.theme.DragAmber
import com.example.ui.theme.GlassBorder
import com.example.ui.theme.IceWhite
import com.example.ui.theme.ObsidianVoid
import com.example.ui.theme.OpticalBlue
import com.example.ui.theme.OpticalCyan
import com.example.ui.theme.PalmEmerald
import com.example.ui.theme.PinchMagenta
import com.example.ui.theme.TwoHandViolet

/**
 * 60-120 Hz zero-allocation spatial overlay drawing:
 * - Optional calibration test square (toggleable inside Settings app)
 * - 21 hand landmarks, bone connections, and Left/Right labels for up to 2 hands
 * - Subtle 3D edge radar glow when floating room displays are off to the left or right
 * - Two-hand pinch resize tether
 * - Luminous circular cursor at index fingertip with pinch glow & Open-Palm dock-hold arc
 */
@Composable
fun SpatialOverlayCanvas(
  renderState: RenderLoopState,
  renderTick: () -> Long,
  modifier: Modifier = Modifier,
) {
  val density = LocalDensity.current

  val drawAssets =
    remember(density) {
      with(density) {
        OverlayDrawAssets(
          boneShadowStroke = Stroke(width = 4.2.dp.toPx(), cap = StrokeCap.Round),
          boneStroke = Stroke(width = 2.0.dp.toPx(), cap = StrokeCap.Round),
          pinchBridgeStroke = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round),
          twoHandBeamStroke = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round),
          cursorRingStroke = Stroke(width = 2.6.dp.toPx()),
          cursorOuterRingStroke = Stroke(width = 1.3.dp.toPx()),
          palmArcStroke = Stroke(width = 3.4.dp.toPx(), cap = StrokeCap.Round),
          squareBorderStroke = Stroke(width = 2.dp.toPx()),
          squareBracketStroke = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round),
          squareCornerRadius = CornerRadius(18.dp.toPx(), 18.dp.toPx()),
          radarCornerRadius = CornerRadius(8.dp.toPx(), 8.dp.toPx()),
          jointRadiusPx = 3.4.dp.toPx(),
          tipRadiusPx = 5.2.dp.toPx(),
          cursorBaseRadiusPx = 13.dp.toPx(),
          cursorPinchRadiusPx = 22.dp.toPx(),
          bracketLenPx = 16.dp.toPx(),
          labelOffsetYPx = 24.dp.toPx(),
          badgePadHPx = 9.dp.toPx(),
          badgePadVPx = 5.dp.toPx(),
          badgeCornerPx = 8.dp.toPx(),
          radarInsetPx = 12.dp.toPx(),
          radarWidthPx = 6.dp.toPx(),
          radarHeightPx = 56.dp.toPx(),
          labelPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
              color = IceWhite.toArgb()
              textSize = 11.5.dp.toPx()
              typeface = Typeface.MONOSPACE
              textAlign = Paint.Align.CENTER
              isFakeBoldText = true
            },
          badgeBgPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
              color = ObsidianVoid.copy(alpha = 0.78f).toArgb()
              style = Paint.Style.FILL
            },
          badgeStrokePaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
              color = OpticalCyan.copy(alpha = 0.65f).toArgb()
              style = Paint.Style.STROKE
              strokeWidth = 1.dp.toPx()
            },
          badgeRect = RectF(),
        )
      }
    }

  Canvas(modifier = modifier.fillMaxSize().testTag("spatial_overlay_canvas")) {
    @Suppress("UNUSED_VARIABLE")
    val tick = renderTick()

    // 1. Optional precision calibration test square
    if (renderState.showCalibrationBox) {
      drawDraggableTestSquare(renderState.square, drawAssets)
    }

    // 2. Subtle 3D off-screen window radar strips on left/right edges
    drawOffscreenWindowRadar(renderState, drawAssets)

    // 3. Hand skeleton landmarks, bones, and handedness badges
    if (renderState.showLandmarks) {
      drawHandSkeletons(renderState, drawAssets)
    }

    // 4. Two-hand pinch tether line & live distance pill
    if (renderState.gestureSnapshot.isTwoHandPinching) {
      drawTwoHandPinchTether(renderState, drawAssets)
    }

    // 5. Smooth 60-120 Hz luminous index-tip cursor + Open-Palm dock charge ring
    drawSpatialCursor(renderState, drawAssets)
  }
}

private fun DrawScope.drawOffscreenWindowRadar(
  renderState: RenderLoopState,
  assets: OverlayDrawAssets,
) {
  val midY = size.height * 0.5f
  val halfH = assets.radarHeightPx * 0.5f

  if (renderState.offscreenLeftCount > 0) {
    drawRoundRect(
      color = OpticalCyan.copy(alpha = 0.24f),
      topLeft = Offset(assets.radarInsetPx - 3f, midY - halfH - 4f),
      size = Size(assets.radarWidthPx + 6f, assets.radarHeightPx + 8f),
      cornerRadius = assets.radarCornerRadius,
    )
    drawRoundRect(
      color = OpticalCyan.copy(alpha = 0.85f),
      topLeft = Offset(assets.radarInsetPx, midY - halfH),
      size = Size(assets.radarWidthPx, assets.radarHeightPx),
      cornerRadius = assets.radarCornerRadius,
    )
  }

  if (renderState.offscreenRightCount > 0) {
    val rightX = size.width - assets.radarInsetPx - assets.radarWidthPx
    drawRoundRect(
      color = OpticalCyan.copy(alpha = 0.24f),
      topLeft = Offset(rightX - 3f, midY - halfH - 4f),
      size = Size(assets.radarWidthPx + 6f, assets.radarHeightPx + 8f),
      cornerRadius = assets.radarCornerRadius,
    )
    drawRoundRect(
      color = OpticalCyan.copy(alpha = 0.85f),
      topLeft = Offset(rightX, midY - halfH),
      size = Size(assets.radarWidthPx, assets.radarHeightPx),
      cornerRadius = assets.radarCornerRadius,
    )
  }
}

private fun DrawScope.drawDraggableTestSquare(
  square: MutableTestSquareState,
  assets: OverlayDrawAssets,
) {
  if (!square.initialized) return

  val half = square.halfSizePx
  val left = square.centerX - half
  val top = square.centerY - half
  val side = half * 2f

  val accentColor =
    when {
      square.isGrabbed -> PinchMagenta
      square.isHovered -> OpticalCyan
      else -> IceWhite.copy(alpha = 0.72f)
    }

  if (square.isGrabbed || square.isHovered) {
    val bloomPad = if (square.isGrabbed) 10f else 6f
    drawRoundRect(
      color = accentColor.copy(alpha = if (square.isGrabbed) 0.22f else 0.12f),
      topLeft = Offset(left - bloomPad, top - bloomPad),
      size = Size(side + bloomPad * 2f, side + bloomPad * 2f),
      cornerRadius = assets.squareCornerRadius,
    )
  }

  drawRoundRect(
    color =
      if (square.isGrabbed) {
        PinchMagenta.copy(alpha = 0.20f)
      } else if (square.isHovered) {
        OpticalCyan.copy(alpha = 0.14f)
      } else {
        ObsidianVoid.copy(alpha = 0.48f)
      },
    topLeft = Offset(left, top),
    size = Size(side, side),
    cornerRadius = assets.squareCornerRadius,
  )

  drawRoundRect(
    color = if (square.isGrabbed || square.isHovered) accentColor else GlassBorder,
    topLeft = Offset(left, top),
    size = Size(side, side),
    cornerRadius = assets.squareCornerRadius,
    style = assets.squareBorderStroke,
  )

  val inset = 10f
  val bLen = assets.bracketLenPx
  val bx0 = left + inset
  val by0 = top + inset
  val bx1 = left + side - inset
  val by1 = top + side - inset

  drawLine(accentColor, Offset(bx0, by0), Offset(bx0 + bLen, by0), assets.squareBracketStroke.width, StrokeCap.Round)
  drawLine(accentColor, Offset(bx0, by0), Offset(bx0, by0 + bLen), assets.squareBracketStroke.width, StrokeCap.Round)
  drawLine(accentColor, Offset(bx1, by0), Offset(bx1 - bLen, by0), assets.squareBracketStroke.width, StrokeCap.Round)
  drawLine(accentColor, Offset(bx1, by0), Offset(bx1, by0 + bLen), assets.squareBracketStroke.width, StrokeCap.Round)
  drawLine(accentColor, Offset(bx0, by1), Offset(bx0 + bLen, by1), assets.squareBracketStroke.width, StrokeCap.Round)
  drawLine(accentColor, Offset(bx0, by1), Offset(bx0, by1 - bLen), assets.squareBracketStroke.width, StrokeCap.Round)
  drawLine(accentColor, Offset(bx1, by1), Offset(bx1 - bLen, by1), assets.squareBracketStroke.width, StrokeCap.Round)
  drawLine(accentColor, Offset(bx1, by1), Offset(bx1, by1 - bLen), assets.squareBracketStroke.width, StrokeCap.Round)

  val cross = 9f
  drawLine(accentColor.copy(alpha = 0.85f), Offset(square.centerX - cross, square.centerY), Offset(square.centerX + cross, square.centerY), 1.6f)
  drawLine(accentColor.copy(alpha = 0.85f), Offset(square.centerX, square.centerY - cross), Offset(square.centerX, square.centerY + cross), 1.6f)

  val canvas = drawContext.canvas.nativeCanvas
  assets.labelPaint.color = accentColor.toArgb()
  val titleText = if (square.isGrabbed) "LOCKED" else if (square.isHovered) "PINCH NOW" else "TEST TARGET"
  canvas.drawText(titleText, square.centerX, square.centerY + half - 18f, assets.labelPaint)
}

private fun DrawScope.drawHandSkeletons(
  renderState: RenderLoopState,
  assets: OverlayDrawAssets,
) {
  val frame = renderState.frame
  if (frame.handCount <= 0) return

  val bonePairs = HAND_BONE_CONNECTIONS
  val gestureSnap = renderState.gestureSnapshot

  for (slot in 0 until MAX_HANDS) {
    val hand = frame.hands[slot]
    if (!hand.present) continue

    val xy = hand.screenXY
    val isRight = hand.isRightHand
    val handColor = if (isRight) OpticalCyan else TwoHandViolet
    val isPinching =
      if (slot == frame.primaryHandSlot) {
        gestureSnap.isPrimaryPinching
      } else {
        gestureSnap.isSecondaryPinching
      }

    var i = 0
    while (i < bonePairs.size) {
      val a = bonePairs[i] * 2
      val b = bonePairs[i + 1] * 2
      val start = Offset(xy[a], xy[a + 1])
      val end = Offset(xy[b], xy[b + 1])

      drawLine(
        color = ObsidianVoid.copy(alpha = 0.50f),
        start = start,
        end = end,
        strokeWidth = assets.boneShadowStroke.width,
        cap = StrokeCap.Round,
      )
      drawLine(
        color = handColor.copy(alpha = 0.82f),
        start = start,
        end = end,
        strokeWidth = assets.boneStroke.width,
        cap = StrokeCap.Round,
      )
      i += 2
    }

    val thumbX = xy[HandLandmarkIndex.THUMB_TIP * 2]
    val thumbY = xy[HandLandmarkIndex.THUMB_TIP * 2 + 1]
    val indexX = xy[HandLandmarkIndex.INDEX_TIP * 2]
    val indexY = xy[HandLandmarkIndex.INDEX_TIP * 2 + 1]
    drawLine(
      color = if (isPinching) PinchMagenta else handColor.copy(alpha = 0.38f),
      start = Offset(thumbX, thumbY),
      end = Offset(indexX, indexY),
      strokeWidth = assets.pinchBridgeStroke.width,
      cap = StrokeCap.Round,
    )

    for (lm in 0 until HAND_LANDMARK_COUNT) {
      val px = xy[lm * 2]
      val py = xy[lm * 2 + 1]
      val isTip = lm == 4 || lm == 8 || lm == 12 || lm == 16 || lm == 20
      val radius = if (isTip) assets.tipRadiusPx else assets.jointRadiusPx
      val nodeColor =
        when {
          isPinching && (lm == 4 || lm == 8) -> PinchMagenta
          lm == HandLandmarkIndex.INDEX_TIP -> IceWhite
          isTip -> handColor
          else -> OpticalBlue.copy(alpha = 0.90f)
        }

      drawCircle(ObsidianVoid.copy(alpha = 0.68f), radius + 2.0f, Offset(px, py))
      drawCircle(nodeColor, radius, Offset(px, py))
    }

    val wristX = xy[HandLandmarkIndex.WRIST * 2]
    val wristY = xy[HandLandmarkIndex.WRIST * 2 + 1] + assets.labelOffsetYPx
    drawLabelBadge(
      text = if (isRight) "RIGHT" else "LEFT",
      centerX = wristX,
      centerY = wristY,
      borderColor = handColor,
      assets = assets,
    )
  }
}

private fun DrawScope.drawTwoHandPinchTether(
  renderState: RenderLoopState,
  assets: OverlayDrawAssets,
) {
  val snap = renderState.gestureSnapshot
  val start = Offset(snap.hand0PinchX, snap.hand0PinchY)
  val end = Offset(snap.hand1PinchX, snap.hand1PinchY)

  drawLine(
    color = TwoHandViolet.copy(alpha = 0.28f),
    start = start,
    end = end,
    strokeWidth = assets.twoHandBeamStroke.width * 3.2f,
    cap = StrokeCap.Round,
  )
  drawLine(
    color = TwoHandViolet,
    start = start,
    end = end,
    strokeWidth = assets.twoHandBeamStroke.width,
    cap = StrokeCap.Round,
  )
  drawCircle(TwoHandViolet, 9f, start)
  drawCircle(TwoHandViolet, 9f, end)

  val midX = (start.x + end.x) * 0.5f
  val midY = (start.y + end.y) * 0.5f - 18f
  drawLabelBadge(
    text = "RESIZE ${snap.twoHandDistancePx.toInt()} px",
    centerX = midX,
    centerY = midY,
    borderColor = TwoHandViolet,
    assets = assets,
  )
}

private fun DrawScope.drawSpatialCursor(
  renderState: RenderLoopState,
  assets: OverlayDrawAssets,
) {
  val cursor = renderState.cursor
  if (!cursor.isVisible || cursor.visibilityAlpha <= 0.01f) return

  val alpha = cursor.visibilityAlpha.coerceIn(0f, 1f)
  val pinchT = cursor.pinchVisualProgress.coerceIn(0f, 1f)
  val state = renderState.gestureSnapshot.state
  val isScrolling = state == GestureState.SCROLL_DRAG
  val center = Offset(cursor.x, cursor.y)

  val activePinchColor =
    when {
      isScrolling -> PalmEmerald
      state == GestureState.DRAG -> DragAmber
      else -> PinchMagenta
    }
  val primaryColor = lerp(OpticalCyan, activePinchColor, pinchT)

  val baseRadius = assets.cursorBaseRadiusPx
  val radius = baseRadius + (assets.cursorPinchRadiusPx - baseRadius) * pinchT
  val glowScale = 1f + 0.35f * pinchT

  // Layered optical glow bloom
  drawCircle(
    color = primaryColor.copy(alpha = (0.10f + 0.12f * pinchT) * alpha),
    radius = radius * 2.15f * glowScale,
    center = center,
  )
  drawCircle(
    color = primaryColor.copy(alpha = (0.18f + 0.16f * pinchT) * alpha),
    radius = radius * 1.48f * glowScale,
    center = center,
  )
  drawCircle(
    color = primaryColor.copy(alpha = (0.16f + 0.24f * pinchT) * alpha),
    radius = radius,
    center = center,
  )
  drawCircle(
    color = primaryColor.copy(alpha = 0.95f * alpha),
    radius = radius,
    center = center,
    style = assets.cursorRingStroke,
  )

  if (pinchT > 0.08f) {
    drawCircle(
      color = IceWhite.copy(alpha = 0.80f * pinchT * alpha),
      radius = radius * 0.56f,
      center = center,
      style = assets.cursorOuterRingStroke,
    )
  }

  // Distinct Double-Pinch Scroll visual badge
  if (isScrolling) {
    drawLabelBadge(
      text = "SCROLL",
      centerX = center.x,
      centerY = center.y - radius - 18f,
      borderColor = PalmEmerald,
      assets = assets,
    )
  }

  // 5-Second Open-Palm hold progress arc + live countdown for summoning Apps & Settings Dock
  val palmProgress = renderState.openPalmHoldProgress
  if (palmProgress > 0.03f) {
    val arcR = radius * 1.75f
    drawArc(
      color = PalmEmerald.copy(alpha = 0.95f * alpha),
      startAngle = -90f,
      sweepAngle = 360f * palmProgress.coerceIn(0f, 1f),
      useCenter = false,
      topLeft = Offset(center.x - arcR, center.y - arcR),
      size = Size(arcR * 2f, arcR * 2f),
      style = assets.palmArcStroke,
    )
    drawLabelBadge(
      text = "APPS ${renderState.openPalmSecondsRemaining}s",
      centerX = center.x,
      centerY = center.y - arcR - 18f,
      borderColor = PalmEmerald,
      assets = assets,
    )
  }

  drawCircle(
    color = IceWhite.copy(alpha = 0.96f * alpha),
    radius = 3.4f + 1.8f * pinchT,
    center = center,
  )
}

private fun DrawScope.drawLabelBadge(
  text: String,
  centerX: Float,
  centerY: Float,
  borderColor: Color,
  assets: OverlayDrawAssets,
) {
  val textWidth = assets.labelPaint.measureText(text)
  val fm = assets.labelPaint.fontMetrics
  val textHeight = fm.descent - fm.ascent
  val halfW = textWidth * 0.5f + assets.badgePadHPx
  val halfH = textHeight * 0.5f + assets.badgePadVPx

  val rect = assets.badgeRect
  rect.set(centerX - halfW, centerY - halfH, centerX + halfW, centerY + halfH)

  val native = drawContext.canvas.nativeCanvas
  assets.badgeStrokePaint.color = borderColor.copy(alpha = 0.85f).toArgb()
  assets.labelPaint.color = IceWhite.toArgb()

  native.drawRoundRect(rect, assets.badgeCornerPx, assets.badgeCornerPx, assets.badgeBgPaint)
  native.drawRoundRect(rect, assets.badgeCornerPx, assets.badgeCornerPx, assets.badgeStrokePaint)
  val baseline = centerY - (fm.ascent + fm.descent) * 0.5f
  native.drawText(text, centerX, baseline, assets.labelPaint)
}

private class OverlayDrawAssets(
  val boneShadowStroke: Stroke,
  val boneStroke: Stroke,
  val pinchBridgeStroke: Stroke,
  val twoHandBeamStroke: Stroke,
  val cursorRingStroke: Stroke,
  val cursorOuterRingStroke: Stroke,
  val palmArcStroke: Stroke,
  val squareBorderStroke: Stroke,
  val squareBracketStroke: Stroke,
  val squareCornerRadius: CornerRadius,
  val radarCornerRadius: CornerRadius,
  val jointRadiusPx: Float,
  val tipRadiusPx: Float,
  val cursorBaseRadiusPx: Float,
  val cursorPinchRadiusPx: Float,
  val bracketLenPx: Float,
  val labelOffsetYPx: Float,
  val badgePadHPx: Float,
  val badgePadVPx: Float,
  val badgeCornerPx: Float,
  val radarInsetPx: Float,
  val radarWidthPx: Float,
  val radarHeightPx: Float,
  val labelPaint: Paint,
  val badgeBgPaint: Paint,
  val badgeStrokePaint: Paint,
  val badgeRect: RectF,
)
