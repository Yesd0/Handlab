package com.example.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.gesture.GestureState
import com.example.gesture.HandPose
import com.example.spatial.GlassStyle
import com.example.spatial.SpatialTouchBridge
import com.example.ui.theme.DragAmber
import com.example.ui.theme.FistCoral
import com.example.ui.theme.GlassBorder
import com.example.ui.theme.IceWhite
import com.example.ui.theme.ObsidianContainer
import com.example.ui.theme.ObsidianVoid
import com.example.ui.theme.OpticalCyan
import com.example.ui.theme.PalmEmerald
import com.example.ui.theme.PinchMagenta
import com.example.ui.theme.SlateSilver
import com.example.ui.theme.TwoHandViolet
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Full HandLab Settings & Calibration App hosted inside a movable 3D floating glass window.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsAppContent(
  windowId: String,
  windowZIndex: Float,
  uiState: HandLabUiState,
  touchBridge: SpatialTouchBridge,
  hoveredTargetId: String?,
  callbacks: SettingsAppCallbacks,
) {
  val config = uiState.config
  val telemetry = uiState.telemetry
  val targetZ = windowZIndex + 2f

  Column(
    modifier =
      Modifier.fillMaxSize()
        .verticalScroll(rememberScrollState())
        .padding(horizontal = 14.dp, vertical = 10.dp)
        .testTag("settings_app_content"),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    // Section 1: Desktop Mode & Glass Display
    SettingsSectionHeader("DESKTOP & GLASS DISPLAY")
    FlowRow(
      horizontalArrangement = Arrangement.spacedBy(6.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      val desktopId = "$windowId:desktop_mode"
      SpatialPillToggle(
        id = desktopId,
        label = if (config.desktopModeEnabled) "Desktop Mode ON" else "Mobile Web",
        selected = config.desktopModeEnabled,
        hovered = hoveredTargetId == desktopId,
        accent = PalmEmerald,
        touchBridge = touchBridge,
        zIndex = targetZ,
        onClick = callbacks.onToggleDesktopMode,
      )
      GlassStyle.entries.forEach { style ->
        val id = "$windowId:glass:${style.name}"
        SpatialPillToggle(
          id = id,
          label = style.displayLabel,
          selected = config.glassStyle == style,
          hovered = hoveredTargetId == id,
          accent = OpticalCyan,
          touchBridge = touchBridge,
          zIndex = targetZ,
          onClick = { callbacks.onSelectGlassStyle(style) },
        )
      }
    }

    SettingsSlider(
      label = "Glass Tint Opacity",
      valueText = "${(config.glassOpacity * 100f).roundToInt()}%",
      value = config.glassOpacity,
      range = 0.18f..0.92f,
      onValueChange = callbacks.onGlassOpacityChange,
      accent = OpticalCyan,
      testTag = "slider_glass_opacity",
    )

    HorizontalDivider(color = GlassBorder.copy(alpha = 0.35f))

    // Section 2: 6DoF World-Fixed 3D Rooms & Camera
    SettingsSectionHeader("6DoF WORLD-FIXED 3D SPACE & ROOMS")
    FlowRow(
      horizontalArrangement = Arrangement.spacedBy(6.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      uiState.rooms.forEach { room ->
        val id = "$windowId:room:${room.id}"
        val count = uiState.windows.count { it.roomId == room.id }
        SpatialPillToggle(
          id = id,
          label = "${room.name} ($count)",
          selected = uiState.activeRoomId == room.id,
          hovered = hoveredTargetId == id,
          accent = TwoHandViolet,
          touchBridge = touchBridge,
          zIndex = targetZ,
          onClick = { callbacks.onSelectRoom(room.id) },
        )
      }
      val addRoomId = "$windowId:add_room"
      SpatialActionChip(
        id = addRoomId,
        label = "New Room",
        icon = Icons.Rounded.Add,
        hovered = hoveredTargetId == addRoomId,
        accent = PalmEmerald,
        touchBridge = touchBridge,
        zIndex = targetZ,
        onClick = callbacks.onAddRoom,
      )
    }

    FlowRow(
      horizontalArrangement = Arrangement.spacedBy(6.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      val mode3dId = "$windowId:toggle_3d"
      SpatialPillToggle(
        id = mode3dId,
        label = if (config.spatial3dEnabled) "6DoF World Lock ON" else "World Lock OFF",
        selected = config.spatial3dEnabled,
        hovered = hoveredTargetId == mode3dId,
        accent = OpticalCyan,
        touchBridge = touchBridge,
        zIndex = targetZ,
        onClick = callbacks.onToggleSpatial3d,
      )

      val recenterId = "$windowId:recenter_3d"
      SpatialActionChip(
        id = recenterId,
        label = "Recenter 6DoF",
        icon = Icons.Rounded.CenterFocusStrong,
        hovered = hoveredTargetId == recenterId,
        accent = OpticalCyan,
        touchBridge = touchBridge,
        zIndex = targetZ,
        onClick = callbacks.onRecenter3dSpace,
      )

      val stepFwdId = "$windowId:step_fwd"
      SpatialActionChip(
        id = stepFwdId,
        label = "Walk +0.6m",
        icon = Icons.Rounded.ArrowUpward,
        hovered = hoveredTargetId == stepFwdId,
        accent = PalmEmerald,
        touchBridge = touchBridge,
        zIndex = targetZ,
        onClick = { callbacks.onWalkNudge(0.6f) },
      )

      val stepBackId = "$windowId:step_back"
      SpatialActionChip(
        id = stepBackId,
        label = "Walk -0.6m",
        icon = Icons.Rounded.ArrowDownward,
        hovered = hoveredTargetId == stepBackId,
        accent = DragAmber,
        touchBridge = touchBridge,
        zIndex = targetZ,
        onClick = { callbacks.onWalkNudge(-0.6f) },
      )

      val camId = "$windowId:switch_cam"
      SpatialActionChip(
        id = camId,
        label = if (uiState.useFrontCamera) "Camera: Front" else "Camera: Rear",
        icon = Icons.Rounded.Cameraswitch,
        hovered = hoveredTargetId == camId,
        accent = DragAmber,
        touchBridge = touchBridge,
        zIndex = targetZ,
        onClick = callbacks.onSwitchCamera,
      )
    }

    Text(
      text =
        String.format(
          Locale.US,
          "6DoF POS (%+.1f, %+.1f, %+.1f)m · YAW %+.0f° · %s",
          uiState.camX,
          uiState.camY,
          uiState.camZ,
          uiState.cameraYawDeg,
          telemetry.vioStatus,
        ),
      style = MaterialTheme.typography.labelSmall,
      color = OpticalCyan.copy(alpha = 0.9f),
    )

    HorizontalDivider(color = GlassBorder.copy(alpha = 0.35f))

    // Section 3: Tiny On-Device AI & Pro Touch
    SettingsSectionHeader("ON-DEVICE TINY AI & PRO TOUCH")
    FlowRow(
      horizontalArrangement = Arrangement.spacedBy(6.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      val aiId = "$windowId:ai_assist"
      SpatialPillToggle(
        id = aiId,
        label = if (config.aiHandAssistEnabled) "Tiny Hand AI ON" else "Tiny Hand AI OFF",
        selected = config.aiHandAssistEnabled,
        hovered = hoveredTargetId == aiId,
        accent = TwoHandViolet,
        touchBridge = touchBridge,
        zIndex = targetZ,
        onClick = callbacks.onToggleAiHandAssist,
      )

      val antiDipId = "$windowId:anti_dip"
      SpatialPillToggle(
        id = antiDipId,
        label = if (config.antiDipEnabled) "Anti-Dip Lock ON" else "Anti-Dip OFF",
        selected = config.antiDipEnabled,
        hovered = hoveredTargetId == antiDipId,
        accent = PalmEmerald,
        touchBridge = touchBridge,
        zIndex = targetZ,
        onClick = callbacks.onToggleAntiDip,
      )

      val ergoId = "$windowId:ergonomic_zone"
      SpatialPillToggle(
        id = ergoId,
        label = if (config.ergonomicZoneEnabled) "Ergonomic Reach ON" else "Full Reach",
        selected = config.ergonomicZoneEnabled,
        hovered = hoveredTargetId == ergoId,
        accent = OpticalCyan,
        touchBridge = touchBridge,
        zIndex = targetZ,
        onClick = callbacks.onToggleErgonomicZone,
      )

      val soundId = "$windowId:spatial_sound"
      SpatialPillToggle(
        id = soundId,
        label = if (config.spatialSoundEnabled) "Click Audio ON" else "Click Audio OFF",
        selected = config.spatialSoundEnabled,
        hovered = hoveredTargetId == soundId,
        accent = TwoHandViolet,
        touchBridge = touchBridge,
        zIndex = targetZ,
        onClick = callbacks.onToggleSpatialSound,
      )

      val landmarksId = "$windowId:landmarks"
      SpatialPillToggle(
        id = landmarksId,
        label = if (config.showLandmarks) "Landmarks ON" else "Landmarks OFF",
        selected = config.showLandmarks,
        hovered = hoveredTargetId == landmarksId,
        accent = OpticalCyan,
        touchBridge = touchBridge,
        zIndex = targetZ,
        onClick = callbacks.onToggleLandmarks,
      )

      val filterId = "$windowId:filter"
      SpatialPillToggle(
        id = filterId,
        label = if (config.filterEnabled) "1€ Filter: SMOOTH" else "1€ Filter: RAW",
        selected = config.filterEnabled,
        hovered = hoveredTargetId == filterId,
        accent = if (config.filterEnabled) PalmEmerald else DragAmber,
        touchBridge = touchBridge,
        zIndex = targetZ,
        onClick = callbacks.onToggleFilter,
      )

      val boxId = "$windowId:calib_box"
      SpatialPillToggle(
        id = boxId,
        label = if (config.showCalibrationBox) "Test Box ON" else "Test Box OFF",
        selected = config.showCalibrationBox,
        hovered = hoveredTargetId == boxId,
        accent = PinchMagenta,
        touchBridge = touchBridge,
        zIndex = targetZ,
        onClick = callbacks.onToggleCalibrationBox,
      )
    }

    Text(
      text =
        String.format(
          Locale.US,
          "%s (%d%%) · Single Pinch=Click · Double Pinch=Scroll · Open Hand 5s=Dock",
          telemetry.aiHandClass.displayLabel,
          (telemetry.aiConfidence * 100f).roundToInt(),
        ),
      style = MaterialTheme.typography.labelSmall,
      color = TwoHandViolet,
    )

    HorizontalDivider(color = GlassBorder.copy(alpha = 0.35f))

    // Section 4: Live Telemetry
    SettingsSectionHeader("LIVE TELEMETRY (${uiState.delegateMode.displayLabel})")
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      SettingsMetricTile("CAM", String.format(Locale.US, "%.0f", telemetry.cameraFps), IceWhite, Modifier.weight(1f))
      SettingsMetricTile("TRK", String.format(Locale.US, "%.0f", telemetry.trackingFps), OpticalCyan, Modifier.weight(1f))
      SettingsMetricTile("RND", String.format(Locale.US, "%.0f", telemetry.renderFps), PalmEmerald, Modifier.weight(1f))
      SettingsMetricTile(
        "LAT",
        String.format(Locale.US, "%.0fms", telemetry.latencyMs),
        if (telemetry.latencyMs <= 50f) PalmEmerald else DragAmber,
        Modifier.weight(1.1f),
      )
    }

    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      val stateColor =
        when (telemetry.gestureState) {
          GestureState.IDLE -> SlateSilver
          GestureState.HOVER -> OpticalCyan
          GestureState.PINCH -> PinchMagenta
          GestureState.DRAG -> DragAmber
          GestureState.SCROLL_DRAG -> PalmEmerald
          GestureState.RELEASE -> PalmEmerald
        }
      val poseColor =
        when (telemetry.primaryPose) {
          HandPose.OPEN_PALM -> PalmEmerald
          HandPose.FIST -> FistCoral
          HandPose.PINCH -> PinchMagenta
          else -> SlateSilver
        }
      Text(
        text = "${telemetry.gestureState.name} · ${telemetry.primaryPose.displayLabel}",
        style = MaterialTheme.typography.labelMedium,
        color = if (telemetry.gestureState == GestureState.IDLE) poseColor else stateColor,
      )
      Text(
        text = String.format(Locale.US, "CONF %d%%", (telemetry.handConfidence * 100f).roundToInt()),
        style = MaterialTheme.typography.labelSmall,
        color = SlateSilver,
      )
    }

    SettingsPinchGauge(
      ratio = telemetry.pinchRatio,
      startThreshold = config.pinchStartThreshold,
      releaseThreshold = config.pinchReleaseThreshold,
    )

    Text(
      text = uiState.lastEventSummary,
      style = MaterialTheme.typography.labelSmall,
      color = OpticalCyan.copy(alpha = 0.85f),
      maxLines = 1,
    )

    HorizontalDivider(color = GlassBorder.copy(alpha = 0.35f))

    // Section 5: Filter & Gesture Tuning Sliders
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      SettingsSectionHeader("PRECISION TUNING")
      val resetId = "$windowId:reset_defaults"
      SpatialActionChip(
        id = resetId,
        label = "Defaults",
        icon = Icons.Rounded.RestartAlt,
        hovered = hoveredTargetId == resetId,
        accent = SlateSilver,
        touchBridge = touchBridge,
        zIndex = targetZ,
        onClick = callbacks.onResetDefaults,
      )
    }

    SettingsSlider(
      label = "One Euro minCutoff",
      valueText = String.format(Locale.US, "%.2f Hz", config.minCutoff),
      value = config.minCutoff,
      range = 0.05f..5.0f,
      onValueChange = callbacks.onMinCutoffChange,
      accent = OpticalCyan,
      testTag = "slider_min_cutoff",
    )
    SettingsSlider(
      label = "One Euro beta",
      valueText = String.format(Locale.US, "%.3f", config.beta),
      value = config.beta,
      range = 0.0f..1.5f,
      onValueChange = callbacks.onBetaChange,
      accent = OpticalCyan,
      testTag = "slider_beta",
    )
    SettingsSlider(
      label = "Prediction Strength",
      valueText = "${(config.predictionStrength * 100f).roundToInt()}%",
      value = config.predictionStrength,
      range = 0.0f..1.0f,
      onValueChange = callbacks.onPredictionStrengthChange,
      accent = TwoHandViolet,
      testTag = "slider_prediction",
    )
    SettingsSlider(
      label = "Pinch Start Threshold",
      valueText = String.format(Locale.US, "%.2f", config.pinchStartThreshold),
      value = config.pinchStartThreshold,
      range = 0.15f..0.65f,
      onValueChange = callbacks.onPinchStartChange,
      accent = PinchMagenta,
      testTag = "slider_pinch_start",
    )
    SettingsSlider(
      label = "Pinch Release Threshold",
      valueText = String.format(Locale.US, "%.2f", config.pinchReleaseThreshold),
      value = config.pinchReleaseThreshold,
      range = 0.25f..0.85f,
      onValueChange = callbacks.onPinchReleaseChange,
      accent = DragAmber,
      testTag = "slider_pinch_release",
    )
    SettingsSlider(
      label = "Detection Confidence",
      valueText = String.format(Locale.US, "%.2f", config.minDetectionConfidence),
      value = config.minDetectionConfidence,
      range = 0.10f..0.95f,
      onValueChange = callbacks.onDetectionConfidenceChange,
      accent = PalmEmerald,
      testTag = "slider_detection_conf",
    )
    SettingsSlider(
      label = "Tracking Confidence",
      valueText = String.format(Locale.US, "%.2f", config.minTrackingConfidence),
      value = config.minTrackingConfidence,
      range = 0.10f..0.95f,
      onValueChange = callbacks.onTrackingConfidenceChange,
      accent = PalmEmerald,
      testTag = "slider_tracking_conf",
    )
    SettingsSlider(
      label = "Thermal Tracking FPS Cap",
      valueText = "${config.trackingFpsCap} fps",
      value = config.trackingFpsCap.toFloat(),
      range = 10f..60f,
      onValueChange = { callbacks.onTrackingFpsCapChange(it.roundToInt()) },
      accent = IceWhite,
      testTag = "slider_fps_cap",
    )

    Spacer(modifier = Modifier.height(6.dp))
  }
}

@Composable
private fun SettingsSectionHeader(title: String) {
  Text(
    text = title,
    style = MaterialTheme.typography.labelSmall,
    color = SlateSilver,
  )
}

@Composable
private fun SpatialPillToggle(
  id: String,
  label: String,
  selected: Boolean,
  hovered: Boolean,
  accent: Color,
  touchBridge: SpatialTouchBridge,
  zIndex: Float,
  onClick: () -> Unit,
) {
  val bg =
    when {
      hovered -> accent.copy(alpha = 0.34f)
      selected -> accent.copy(alpha = 0.22f)
      else -> ObsidianContainer.copy(alpha = 0.58f)
    }
  val borderColor =
    when {
      hovered -> IceWhite.copy(alpha = 0.85f)
      selected -> accent.copy(alpha = 0.8f)
      else -> GlassBorder.copy(alpha = 0.5f)
    }

  Box(
    modifier =
      Modifier.clip(RoundedCornerShape(12.dp))
        .background(bg)
        .border(1.dp, borderColor, RoundedCornerShape(12.dp))
        .spatialPinchTarget(id = id, touchBridge = touchBridge, zIndex = zIndex, onPinchClick = onClick)
        .clickable(onClick = onClick)
        .padding(horizontal = 10.dp, vertical = 7.dp)
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelMedium,
      color = if (selected || hovered) IceWhite else SlateSilver,
    )
  }
}

@Composable
private fun SpatialActionChip(
  id: String,
  label: String,
  icon: androidx.compose.ui.graphics.vector.ImageVector,
  hovered: Boolean,
  accent: Color,
  touchBridge: SpatialTouchBridge,
  zIndex: Float,
  onClick: () -> Unit,
) {
  Row(
    modifier =
      Modifier.clip(RoundedCornerShape(12.dp))
        .background(if (hovered) accent.copy(alpha = 0.3f) else ObsidianContainer.copy(alpha = 0.58f))
        .border(
          width = 1.dp,
          color = if (hovered) IceWhite else accent.copy(alpha = 0.6f),
          shape = RoundedCornerShape(12.dp),
        )
        .spatialPinchTarget(id = id, touchBridge = touchBridge, zIndex = zIndex, onPinchClick = onClick)
        .clickable(onClick = onClick)
        .padding(horizontal = 10.dp, vertical = 7.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(5.dp),
  ) {
    Icon(imageVector = icon, contentDescription = null, tint = accent, modifier = Modifier.size(14.dp))
    Text(text = label, style = MaterialTheme.typography.labelMedium, color = IceWhite)
  }
}

@Composable
private fun SettingsMetricTile(
  label: String,
  value: String,
  accent: Color,
  modifier: Modifier = Modifier,
) {
  Column(
    modifier =
      modifier
        .clip(RoundedCornerShape(10.dp))
        .background(ObsidianVoid.copy(alpha = 0.55f))
        .border(1.dp, GlassBorder.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
        .padding(vertical = 6.dp, horizontal = 6.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Text(text = label, style = MaterialTheme.typography.labelSmall, color = SlateSilver)
    Text(text = value, style = MaterialTheme.typography.labelMedium, color = accent)
  }
}

@Composable
private fun SettingsPinchGauge(
  ratio: Float,
  startThreshold: Float,
  releaseThreshold: Float,
) {
  Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
      Text("PINCH RATIO", style = MaterialTheme.typography.labelSmall, color = SlateSilver)
      Text(
        text = String.format(Locale.US, "%.2f", ratio),
        style = MaterialTheme.typography.labelMedium,
        color = if (ratio <= startThreshold) PinchMagenta else IceWhite,
      )
    }
    Canvas(modifier = Modifier.fillMaxWidth().height(10.dp)) {
      val maxVal = 1.2f
      val trackH = 5.dp.toPx()
      val top = (size.height - trackH) * 0.5f
      val corner = CornerRadius(trackH * 0.5f, trackH * 0.5f)
      drawRoundRect(ObsidianVoid.copy(alpha = 0.8f), Offset(0f, top), Size(size.width, trackH), corner)
      val startX = (startThreshold / maxVal).coerceIn(0f, 1f) * size.width
      val releaseX = (releaseThreshold / maxVal).coerceIn(0f, 1f) * size.width
      drawRect(DragAmber.copy(alpha = 0.28f), Offset(startX, top), Size((releaseX - startX).coerceAtLeast(2f), trackH))
      val ratioFrac = (ratio / maxVal).coerceIn(0f, 1f)
      val barColor =
        when {
          ratio <= startThreshold -> PinchMagenta
          ratio <= releaseThreshold -> DragAmber
          else -> OpticalCyan
        }
      drawRoundRect(barColor, Offset(0f, top), Size(size.width * ratioFrac, trackH), corner)
      drawLine(PinchMagenta, Offset(startX, 0f), Offset(startX, size.height), strokeWidth = 2.dp.toPx())
      drawLine(DragAmber, Offset(releaseX, 0f), Offset(releaseX, size.height), strokeWidth = 2.dp.toPx())
    }
  }
}

@Composable
private fun SettingsSlider(
  label: String,
  valueText: String,
  value: Float,
  range: ClosedFloatingPointRange<Float>,
  onValueChange: (Float) -> Unit,
  accent: Color,
  testTag: String,
) {
  Column(modifier = Modifier.fillMaxWidth()) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(text = label, style = MaterialTheme.typography.bodySmall, color = IceWhite)
      Text(text = valueText, style = MaterialTheme.typography.labelMedium, color = accent)
    }
    Slider(
      value = value.coerceIn(range.start, range.endInclusive),
      onValueChange = onValueChange,
      valueRange = range,
      modifier = Modifier.fillMaxWidth().height(30.dp).testTag(testTag),
      colors =
        SliderDefaults.colors(
          thumbColor = accent,
          activeTrackColor = accent,
          inactiveTrackColor = ObsidianContainer,
        ),
    )
  }
}
