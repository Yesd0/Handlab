package com.example.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FilterAlt
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.gesture.GestureState
import com.example.gesture.HandPose
import com.example.ui.theme.DragAmber
import com.example.ui.theme.FistCoral
import com.example.ui.theme.GlassBorder
import com.example.ui.theme.GlassScrim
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
 * Toggleable frosted-glass debug telemetry and live filter/gesture tuning panel.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DebugTuningPanel(
  uiState: HandLabUiState,
  onClose: () -> Unit,
  onResetDefaults: () -> Unit,
  onResetTestSquare: () -> Unit,
  onToggleLandmarks: () -> Unit,
  onToggleFilter: () -> Unit,
  onMinCutoffChange: (Float) -> Unit,
  onBetaChange: (Float) -> Unit,
  onPinchStartChange: (Float) -> Unit,
  onPinchReleaseChange: (Float) -> Unit,
  onPredictionStrengthChange: (Float) -> Unit,
  onDetectionConfidenceChange: (Float) -> Unit,
  onTrackingConfidenceChange: (Float) -> Unit,
  onTrackingFpsCapChange: (Int) -> Unit,
  modifier: Modifier = Modifier,
) {
  val telemetry = uiState.telemetry
  val config = uiState.config

  Surface(
    modifier =
      modifier
        .clip(RoundedCornerShape(24.dp))
        .border(1.dp, GlassBorder, RoundedCornerShape(24.dp))
        .testTag("debug_tuning_panel"),
    color = GlassScrim,
    shape = RoundedCornerShape(24.dp),
    tonalElevation = 0.dp,
  ) {
    Column(
      modifier =
        Modifier.fillMaxWidth()
          .navigationBarsPadding()
          .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
      // Header bar
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          Box(
            modifier =
              Modifier.size(8.dp)
                .clip(CircleShape)
                .background(
                  if (telemetry.handCount > 0) OpticalCyan else SlateSilver.copy(alpha = 0.5f)
                )
          )
          Spacer(modifier = Modifier.width(8.dp))
          Text(
            text = "HANDLAB TUNING",
            style = MaterialTheme.typography.titleMedium,
            color = IceWhite,
          )
          Spacer(modifier = Modifier.width(8.dp))
          DelegateChip(label = uiState.delegateMode.displayLabel)
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
          IconButton(
            onClick = onResetTestSquare,
            modifier = Modifier.testTag("reset_square_button"),
          ) {
            Icon(
              imageVector = Icons.Rounded.CenterFocusStrong,
              contentDescription = stringResource(R.string.reset_square_cd),
              tint = OpticalCyan,
            )
          }
          IconButton(
            onClick = onResetDefaults,
            modifier = Modifier.testTag("reset_defaults_button"),
          ) {
            Icon(
              imageVector = Icons.Rounded.RestartAlt,
              contentDescription = stringResource(R.string.reset_defaults_cd),
              tint = SlateSilver,
            )
          }
          IconButton(
            onClick = onClose,
            modifier = Modifier.testTag("close_debug_panel_button"),
          ) {
            Icon(
              imageVector = Icons.Rounded.Close,
              contentDescription = stringResource(R.string.close_debug_panel_cd),
              tint = IceWhite,
            )
          }
        }
      }

      Spacer(modifier = Modifier.height(8.dp))

      Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        // 1. Live FPS & Latency telemetry row
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          MetricTile(
            label = "CAM FPS",
            value = String.format(Locale.US, "%.0f", telemetry.cameraFps),
            accent = IceWhite,
            modifier = Modifier.weight(1f),
          )
          MetricTile(
            label = "TRK FPS",
            value = String.format(Locale.US, "%.0f", telemetry.trackingFps),
            accent = OpticalCyan,
            modifier = Modifier.weight(1f),
          )
          MetricTile(
            label = "RND FPS",
            value = String.format(Locale.US, "%.0f", telemetry.renderFps),
            accent = PalmEmerald,
            modifier = Modifier.weight(1f),
          )
          MetricTile(
            label = "LATENCY",
            value = String.format(Locale.US, "%.0fms", telemetry.latencyMs),
            accent = if (telemetry.latencyMs <= 50f) PalmEmerald else DragAmber,
            modifier = Modifier.weight(1.1f),
          )
        }

        // 2. Live gesture state, pose, confidence, and pinch hysteresis bar
        Column(
          modifier =
            Modifier.fillMaxWidth()
              .clip(RoundedCornerShape(14.dp))
              .background(ObsidianContainer.copy(alpha = 0.72f))
              .border(1.dp, GlassBorder.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
              .padding(12.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Row(
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              StateBadge(state = telemetry.gestureState)
              PoseBadge(pose = telemetry.primaryPose)
            }
            Text(
              text =
                String.format(
                  Locale.US,
                  "CONF %d%%",
                  (telemetry.handConfidence * 100f).roundToInt(),
                ),
              style = MaterialTheme.typography.labelMedium,
              color = SlateSilver,
            )
          }

          PinchRatioGauge(
            ratio = telemetry.pinchRatio,
            startThreshold = config.pinchStartThreshold,
            releaseThreshold = config.pinchReleaseThreshold,
          )

          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = uiState.lastEventSummary,
              style = MaterialTheme.typography.labelSmall,
              color = OpticalCyan.copy(alpha = 0.9f),
              maxLines = 1,
            )
            if (telemetry.isTwoHandPinching) {
              Text(
                text = String.format(Locale.US, "2H: %.0fpx", telemetry.twoHandDistancePx),
                style = MaterialTheme.typography.labelMedium,
                color = TwoHandViolet,
              )
            }
          }
        }

        // 3. Raw vs Smoothed + Landmarks overlay toggles
        FlowRow(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          FilterChip(
            selected = config.showLandmarks,
            onClick = onToggleLandmarks,
            modifier = Modifier.testTag("toggle_landmarks_chip"),
            label = {
              Text(
                text = if (config.showLandmarks) "Landmarks ON" else "Landmarks OFF",
                style = MaterialTheme.typography.labelMedium,
              )
            },
            leadingIcon = {
              Icon(
                imageVector =
                  if (config.showLandmarks) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
              )
            },
            colors =
              FilterChipDefaults.filterChipColors(
                selectedContainerColor = OpticalCyan.copy(alpha = 0.2f),
                selectedLabelColor = OpticalCyan,
                selectedLeadingIconColor = OpticalCyan,
                containerColor = ObsidianContainer.copy(alpha = 0.7f),
                labelColor = SlateSilver,
                iconColor = SlateSilver,
              ),
          )

          FilterChip(
            selected = config.filterEnabled,
            onClick = onToggleFilter,
            modifier = Modifier.testTag("toggle_filter_chip"),
            label = {
              Text(
                text = if (config.filterEnabled) "1€ Filter: SMOOTH" else "1€ Filter: RAW",
                style = MaterialTheme.typography.labelMedium,
              )
            },
            leadingIcon = {
              Icon(
                imageVector = Icons.Rounded.FilterAlt,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
              )
            },
            colors =
              FilterChipDefaults.filterChipColors(
                selectedContainerColor = PalmEmerald.copy(alpha = 0.2f),
                selectedLabelColor = PalmEmerald,
                selectedLeadingIconColor = PalmEmerald,
                containerColor = DragAmber.copy(alpha = 0.2f),
                labelColor = DragAmber,
                iconColor = DragAmber,
              ),
          )
        }

        HorizontalDivider(color = GlassBorder.copy(alpha = 0.4f))

        // 4. Precision tuning sliders
        TuningSlider(
          label = "One Euro minCutoff",
          valueText = String.format(Locale.US, "%.2f Hz", config.minCutoff),
          value = config.minCutoff,
          range = 0.05f..5.0f,
          onValueChange = onMinCutoffChange,
          accentColor = OpticalCyan,
          testTag = "slider_min_cutoff",
        )

        TuningSlider(
          label = "One Euro beta (speed)",
          valueText = String.format(Locale.US, "%.3f", config.beta),
          value = config.beta,
          range = 0.0f..1.5f,
          onValueChange = onBetaChange,
          accentColor = OpticalCyan,
          testTag = "slider_beta",
        )

        TuningSlider(
          label = "Prediction Strength",
          valueText = String.format(Locale.US, "%d%%", (config.predictionStrength * 100f).roundToInt()),
          value = config.predictionStrength,
          range = 0.0f..1.0f,
          onValueChange = onPredictionStrengthChange,
          accentColor = TwoHandViolet,
          testTag = "slider_prediction",
        )

        TuningSlider(
          label = "Pinch Start Threshold",
          valueText = String.format(Locale.US, "%.2f", config.pinchStartThreshold),
          value = config.pinchStartThreshold,
          range = 0.15f..0.65f,
          onValueChange = onPinchStartChange,
          accentColor = PinchMagenta,
          testTag = "slider_pinch_start",
        )

        TuningSlider(
          label = "Pinch Release Threshold",
          valueText = String.format(Locale.US, "%.2f", config.pinchReleaseThreshold),
          value = config.pinchReleaseThreshold,
          range = 0.25f..0.85f,
          onValueChange = onPinchReleaseChange,
          accentColor = DragAmber,
          testTag = "slider_pinch_release",
        )

        TuningSlider(
          label = "Detection Confidence",
          valueText = String.format(Locale.US, "%.2f", config.minDetectionConfidence),
          value = config.minDetectionConfidence,
          range = 0.10f..0.95f,
          onValueChange = onDetectionConfidenceChange,
          accentColor = PalmEmerald,
          testTag = "slider_detection_conf",
        )

        TuningSlider(
          label = "Tracking Confidence",
          valueText = String.format(Locale.US, "%.2f", config.minTrackingConfidence),
          value = config.minTrackingConfidence,
          range = 0.10f..0.95f,
          onValueChange = onTrackingConfidenceChange,
          accentColor = PalmEmerald,
          testTag = "slider_tracking_conf",
        )

        TuningSlider(
          label = "Thermal Tracking FPS Cap",
          valueText = "${config.trackingFpsCap} fps",
          value = config.trackingFpsCap.toFloat(),
          range = 10f..60f,
          onValueChange = { onTrackingFpsCapChange(it.roundToInt()) },
          accentColor = IceWhite,
          testTag = "slider_fps_cap",
        )

        Spacer(modifier = Modifier.height(4.dp))
      }
    }
  }
}

@Composable
private fun MetricTile(
  label: String,
  value: String,
  accent: Color,
  modifier: Modifier = Modifier,
) {
  Column(
    modifier =
      modifier
        .clip(RoundedCornerShape(12.dp))
        .background(ObsidianContainer.copy(alpha = 0.72f))
        .border(1.dp, GlassBorder.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
        .padding(horizontal = 8.dp, vertical = 8.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Text(text = label, style = MaterialTheme.typography.labelSmall, color = SlateSilver)
    Spacer(modifier = Modifier.height(2.dp))
    Text(text = value, style = MaterialTheme.typography.labelLarge, color = accent)
  }
}

@Composable
private fun DelegateChip(label: String) {
  val color =
    when (label) {
      "GPU" -> PalmEmerald
      "CPU" -> DragAmber
      else -> SlateSilver
    }
  Box(
    modifier =
      Modifier.clip(RoundedCornerShape(8.dp))
        .background(color.copy(alpha = 0.16f))
        .border(1.dp, color.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
        .padding(horizontal = 7.dp, vertical = 3.dp)
  ) {
    Text(text = label, style = MaterialTheme.typography.labelSmall, color = color)
  }
}

@Composable
private fun StateBadge(state: GestureState) {
  val color =
    when (state) {
      GestureState.IDLE -> SlateSilver
      GestureState.HOVER -> OpticalCyan
      GestureState.PINCH -> PinchMagenta
      GestureState.DRAG -> DragAmber
      GestureState.RELEASE -> PalmEmerald
    }
  Box(
    modifier =
      Modifier.clip(RoundedCornerShape(8.dp))
        .background(color.copy(alpha = 0.18f))
        .border(1.dp, color.copy(alpha = 0.75f), RoundedCornerShape(8.dp))
        .padding(horizontal = 8.dp, vertical = 4.dp)
  ) {
    Text(text = state.name, style = MaterialTheme.typography.labelMedium, color = color)
  }
}

@Composable
private fun PoseBadge(pose: HandPose) {
  val color =
    when (pose) {
      HandPose.OPEN_PALM -> PalmEmerald
      HandPose.FIST -> FistCoral
      HandPose.PINCH -> PinchMagenta
      HandPose.NEUTRAL -> OpticalCyan
      HandPose.NONE -> SlateSilver
    }
  Text(text = pose.displayLabel, style = MaterialTheme.typography.labelMedium, color = color)
}

@Composable
private fun PinchRatioGauge(
  ratio: Float,
  startThreshold: Float,
  releaseThreshold: Float,
) {
  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Text(
        text = "PINCH RATIO (thumb-index / palm)",
        style = MaterialTheme.typography.labelSmall,
        color = SlateSilver,
      )
      Text(
        text = String.format(Locale.US, "%.2f", ratio),
        style = MaterialTheme.typography.labelMedium,
        color = if (ratio <= startThreshold) PinchMagenta else IceWhite,
      )
    }

    Canvas(modifier = Modifier.fillMaxWidth().height(12.dp)) {
      val maxVal = 1.2f
      val trackH = 6.dp.toPx()
      val trackTop = (size.height - trackH) * 0.5f
      val corner = CornerRadius(trackH * 0.5f, trackH * 0.5f)

      // Track background
      drawRoundRect(
        color = ObsidianVoid.copy(alpha = 0.85f),
        topLeft = Offset(0f, trackTop),
        size = Size(size.width, trackH),
        cornerRadius = corner,
      )

      // Hysteresis band between start & release thresholds
      val startX = (startThreshold / maxVal).coerceIn(0f, 1f) * size.width
      val releaseX = (releaseThreshold / maxVal).coerceIn(0f, 1f) * size.width
      drawRect(
        color = DragAmber.copy(alpha = 0.25f),
        topLeft = Offset(startX, trackTop),
        size = Size((releaseX - startX).coerceAtLeast(2f), trackH),
      )

      // Live pinch ratio fill
      val ratioFrac = (ratio / maxVal).coerceIn(0f, 1f)
      val barColor =
        when {
          ratio <= startThreshold -> PinchMagenta
          ratio <= releaseThreshold -> DragAmber
          else -> OpticalCyan
        }
      drawRoundRect(
        color = barColor,
        topLeft = Offset(0f, trackTop),
        size = Size(size.width * ratioFrac, trackH),
        cornerRadius = corner,
      )

      // Threshold marker pins
      drawLine(PinchMagenta, Offset(startX, 0f), Offset(startX, size.height), strokeWidth = 2.dp.toPx())
      drawLine(DragAmber, Offset(releaseX, 0f), Offset(releaseX, size.height), strokeWidth = 2.dp.toPx())
    }
  }
}

@Composable
private fun TuningSlider(
  label: String,
  valueText: String,
  value: Float,
  range: ClosedFloatingPointRange<Float>,
  onValueChange: (Float) -> Unit,
  accentColor: Color,
  testTag: String,
) {
  Column(modifier = Modifier.fillMaxWidth()) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(text = label, style = MaterialTheme.typography.bodySmall, color = IceWhite)
      Text(text = valueText, style = MaterialTheme.typography.labelMedium, color = accentColor)
    }
    Slider(
      value = value.coerceIn(range.start, range.endInclusive),
      onValueChange = onValueChange,
      valueRange = range,
      modifier = Modifier.fillMaxWidth().height(32.dp).testTag(testTag),
      colors =
        SliderDefaults.colors(
          thumbColor = accentColor,
          activeTrackColor = accentColor,
          inactiveTrackColor = ObsidianContainer,
        ),
    )
  }
}
