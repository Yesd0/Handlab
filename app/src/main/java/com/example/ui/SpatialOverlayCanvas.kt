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
import com.example.ui.theme.PinchMagenta
import com.example.ui.theme.TwoHandViolet

/**
 * 60-120 Hz zero-allocation spatial overlay drawing:
 * - Pinch-draggable precision test square
 * - 21 hand landmarks, bone connections, and Left/Right labels for up to 2 hands
 * - Two-hand pinch distance tether
 * - Luminous circular cursor at the index fingertip with pinch expansion, color shift, and glow
 */
@Composable
fun SpatialOverlayCanvas(
  renderState: RenderLoopState,
  renderTick: () -> Long,
  modifier: Modifier = Modifier,
) {
  val density = LocalDensity.current

  // Pre-allocate all strokes, paints, and rects outside the per-frame DrawScope
  val drawAssets =
    remember(density) {
      with(density) {
        OverlayDrawAssets(
          boneShadowStroke = Stroke(width = 4.5.dp.toPx(), cap = StrokeCap.Round),
          boneStroke = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round),
          pinchBridgeStroke = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round),
          twoHandBeamStroke = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round),
          cursorRingStroke = Stroke(width = 2.6.dp.toPx()),
          cursorOuterRingStroke = Stroke(width = 1.2.dp.toPx()),
          squareBorderStroke = Stroke(width = 2.dp.toPx()),
          squareBracketStroke = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round),
          squareCornerRadius = CornerRadius(18.dp.toPx(), 18.dp.toPx()),
          jointRadiusPx = 3.6.dp.toPx(),
          tipRadiusPx = 5.4.dp.toPx(),
          cursorBaseRadiusPx = 13.dp.toPx(),
          cursorPinchRadiusPx = 22.dp.toPx(),
          bracketLenPx = 16.dp.toPx(),
          labelOffsetYPx = 24.dp.toPx(),
          badgePadHPx = 9.dp.toPx(),
          badgePadVPx = 5.dp.toPx(),
          badgeCornerPx = 8.dp.toPx(),
          labelPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
              color = IceWhite.toArgb()
              textSize = 11.5.dp.toPx()
              typeface = Typeface.MONOSPACE
              textAlign = Paint.Align.CENTER
              isFakeBoldText = true
            },
          subLabelPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
              color = IceWhite.copy(alpha = 0.85f).toArgb()
              textSize = 10.dp.toPx()
              typeface = Typeface.MONOSPACE
              textAlign = Paint.Align.CENTER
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
    // Reading renderTick inside DrawScope limits invalidation to the draw phase (no recomposition)
    @Suppress("UNUSED_VARIABLE")
    val tick = renderTick()

    // 1. Pinch-draggable calibration test square
    drawDraggableTestSquare(renderState.square, drawAssets)

    // 2. Hand skeleton landmarks, bones, and handedness badges
    if (renderState.showLandmarks) {
      drawHandSkeletons(renderState, drawAssets)
    }

    // 3. Two-hand pinch tether line & live distance pill
    if (renderState.gestureSnapshot.isTwoHandPinching) {
      drawTwoHandPinchTether(renderState, drawAssets)
    }

    // 4. Smooth 60-120 Hz luminous index-tip cursor
    drawSpatialCursor(renderState, drawAssets)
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

  // Subtle ambient bloom when hovered or locked
  if (square.isGrabbed || square.isHovered) {
    val bloomPad = if (square.isGrabbed) 10f else 6f
    drawRoundRect(
      color = accentColor.copy(alpha = if (square.isGrabbed) 0.22f else 0.12f),
      topLeft = Offset(left - bloomPad, top - bloomPad),
      size = Size(side + bloomPad * 2f, side + bloomPad * 2f),
      cornerRadius = assets.squareCornerRadius,
    )
  }

  // Translucent obsidian glass body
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

  // Hairline glass border
  drawRoundRect(
    color = if (square.isGrabbed || square.isHovered) accentColor else GlassBorder,
    topLeft = Offset(left, top),
    size = Size(side, side),
    cornerRadius = assets.squareCornerRadius,
    style = assets.squareBorderStroke,
  )

  // Optical reticle corner ticks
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

  // Precision center crosshair
  val cross = 9f
  drawLine(
    color = accentColor.copy(alpha = 0.85f),
    start = Offset(square.centerX - cross, square.centerY),
    end = Offset(square.centerX + cross, square.centerY),
    strokeWidth = 1.6f,
  )
  drawLine(
    color = accentColor.copy(alpha = 0.85f),
    start = Offset(square.centerX, square.centerY - cross),
    end = Offset(square.centerX, square.centerY + cross),
    strokeWidth = 1.6f,
  )

  // Center status caption using pre-allocated native Paint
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

    // 1. Bone connections (shadow pass + crisp luminous stroke)
    var i = 0
    while (i < bonePairs.size) {
      val a = bonePairs[i] * 2
      val b = bonePairs[i + 1] * 2
      val start = Offset(xy[a], xy[a + 1])
      val end = Offset(xy[b], xy[b + 1])

      drawLine(
        color = ObsidianVoid.copy(alpha = 0.55f),
        start = start,
        end = end,
        strokeWidth = assets.boneShadowStroke.width,
        cap = StrokeCap.Round,
      )
      drawLine(
        color = handColor.copy(alpha = 0.88f),
        start = start,
        end = end,
        strokeWidth = assets.boneStroke.width,
        cap = StrokeCap.Round,
      )
      i += 2
    }

    // 2. Dynamic thumb-to-index pinch bridge indicator
    val thumbX = xy[HandLandmarkIndex.THUMB_TIP * 2]
    val thumbY = xy[HandLandmarkIndex.THUMB_TIP * 2 + 1]
    val indexX = xy[HandLandmarkIndex.INDEX_TIP * 2]
    val indexY = xy[HandLandmarkIndex.INDEX_TIP * 2 + 1]
    drawLine(
      color = if (isPinching) PinchMagenta else handColor.copy(alpha = 0.42f),
      start = Offset(thumbX, thumbY),
      end = Offset(indexX, indexY),
      strokeWidth = assets.pinchBridgeStroke.width,
      cap = StrokeCap.Round,
    )

    // 3. All 21 landmark joints (fingertips emphasized)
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
          else -> OpticalBlue.copy(alpha = 0.92f)
        }

      drawCircle(
        color = ObsidianVoid.copy(alpha = 0.72f),
        radius = radius + 2.2f,
        center = Offset(px, py),
      )
      drawCircle(
        color = nodeColor,
        radius = radius,
        center = Offset(px, py),
      )
    }

    // 4. Handedness label badge above wrist
    val wristX = xy[HandLandmarkIndex.WRIST * 2]
    val wristY = xy[HandLandmarkIndex.WRIST * 2 + 1] + assets.labelOffsetYPx
    val labelText = if (isRight) "RIGHT" else "LEFT"
    drawLabelBadge(
      text = labelText,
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
  drawCircle(color = TwoHandViolet, radius = 9f, center = start)
  drawCircle(color = TwoHandViolet, radius = 9f, center = end)

  val midX = (start.x + end.x) * 0.5f
  val midY = (start.y + end.y) * 0.5f - 18f
  val pxRounded = snap.twoHandDistancePx.toInt()
  drawLabelBadge(
    text = "2H $pxRounded px",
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
  val center = Offset(cursor.x, cursor.y)

  val activePinchColor = if (state == GestureState.DRAG) DragAmber else PinchMagenta
  val primaryColor = lerp(OpticalCyan, activePinchColor, pinchT)

  // Cursor grows smoothly on pinch and adds layered radial optical glow (zero shader allocations)
  val baseRadius = assets.cursorBaseRadiusPx
  val radius = baseRadius + (assets.cursorPinchRadiusPx - baseRadius) * pinchT
  val glowScale = 1f + 0.35f * pinchT

  // Soft outer glow bloom layers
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

  // Subtle translucent fill inside cursor ring
  drawCircle(
    color = primaryColor.copy(alpha = (0.16f + 0.24f * pinchT) * alpha),
    radius = radius,
    center = center,
  )

  // Outer precision ring
  drawCircle(
    color = primaryColor.copy(alpha = 0.95f * alpha),
    radius = radius,
    center = center,
    style = assets.cursorRingStroke,
  )

  // Crisp concentric inner halo during active pinch/drag
  if (pinchT > 0.08f) {
    drawCircle(
      color = IceWhite.copy(alpha = 0.80f * pinchT * alpha),
      radius = radius * 0.56f,
      center = center,
      style = assets.cursorOuterRingStroke,
    )
  }

  // Luminous pinpoint center reticle
  drawCircle(
    color = IceWhite.copy(alpha = 0.96f * alpha),
    radius = (3.4f + 1.8f * pinchT),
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
  val squareBorderStroke: Stroke,
  val squareBracketStroke: Stroke,
  val squareCornerRadius: CornerRadius,
  val jointRadiusPx: Float,
  val tipRadiusPx: Float,
  val cursorBaseRadiusPx: Float,
  val cursorPinchRadiusPx: Float,
  val bracketLenPx: Float,
  val labelOffsetYPx: Float,
  val badgePadHPx: Float,
  val badgePadVPx: Float,
  val badgeCornerPx: Float,
  val labelPaint: Paint,
  val subLabelPaint: Paint,
  val badgeBgPaint: Paint,
  val badgeStrokePaint: Paint,
  val badgeRect: RectF,
)
