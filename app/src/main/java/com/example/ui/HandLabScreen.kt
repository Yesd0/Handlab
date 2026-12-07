package com.example.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.R
import com.example.gesture.GestureState
import com.example.tracking.ModelStatus
import com.example.ui.theme.DragAmber
import com.example.ui.theme.ErrorCrimson
import com.example.ui.theme.GlassBorder
import com.example.ui.theme.GlassScrim
import com.example.ui.theme.IceWhite
import com.example.ui.theme.ObsidianContainer
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.ObsidianVoid
import com.example.ui.theme.OpticalCyan
import com.example.ui.theme.PalmEmerald
import com.example.ui.theme.PinchMagenta
import com.example.ui.theme.SlateSilver
import com.example.ui.theme.TwoHandViolet
import java.util.Locale
import kotlinx.coroutines.isActive

@Composable
fun HandLabScreen(
  viewModel: HandLabViewModel = viewModel(),
) {
  val context = LocalContext.current
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()

  var hasCameraPermission by remember {
    mutableStateOf(
      ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
        PackageManager.PERMISSION_GRANTED
    )
  }
  var permissionDeniedOnce by remember { mutableStateOf(false) }

  val permissionLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
      hasCameraPermission = granted
      if (!granted) {
        permissionDeniedOnce = true
      }
    }

  LaunchedEffect(Unit) {
    if (!hasCameraPermission) {
      permissionLauncher.launch(Manifest.permission.CAMERA)
    }
  }

  BackHandler(enabled = uiState.isDebugPanelOpen) { viewModel.setDebugPanelOpen(false) }

  if (!hasCameraPermission) {
    CameraPermissionScreen(
      showSettingsButton = permissionDeniedOnce,
      onRequestPermission = { permissionLauncher.launch(Manifest.permission.CAMERA) },
      onOpenSettings = {
        val intent =
          Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
          }
        context.startActivity(intent)
      },
    )
    return
  }

  LiveTrackingWorkspace(
    uiState = uiState,
    viewModel = viewModel,
  )
}

@Composable
private fun LiveTrackingWorkspace(
  uiState: HandLabUiState,
  viewModel: HandLabViewModel,
) {
  val lifecycleOwner = LocalLifecycleOwner.current
  val density = LocalDensity.current

  var viewportSize by remember { mutableStateOf(IntSize.Zero) }
  var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }
  val renderTick = remember { mutableLongStateOf(0L) }
  val squareHalfSizePx = remember(density) { with(density) { 58.dp.toPx() } }

  // Rebind camera cleanly whenever PreviewView, lifecycle, or front/back selection changes
  LaunchedEffect(previewViewRef, lifecycleOwner, uiState.useFrontCamera) {
    val pv = previewViewRef ?: return@LaunchedEffect
    viewModel.bindCamera(lifecycleOwner = lifecycleOwner, previewView = pv)
  }

  DisposableEffect(Unit) {
    onDispose { viewModel.unbindCamera() }
  }

  // Independent 60-120 Hz display-refresh render loop (decoupled from 30 fps ML tracking rate)
  LaunchedEffect(viewModel) {
    while (isActive) {
      withFrameNanos { frameTimeNanos ->
        val size = viewportSize
        if (size.width > 0 && size.height > 0) {
          viewModel.stepRenderFrame(
            frameTimeNanos = frameTimeNanos,
            viewWidth = size.width.toFloat(),
            viewHeight = size.height.toFloat(),
            squareHalfSizePx = squareHalfSizePx,
          )
          renderTick.longValue = frameTimeNanos
        }
      }
    }
  }

  BoxWithConstraints(
    modifier =
      Modifier.fillMaxSize()
        .background(ObsidianVoid)
        .onSizeChanged { viewportSize = it }
  ) {
    val isWideLayout = maxWidth >= 640.dp
    val panelMaxHeight = maxHeight * 0.56f

    // 1. Full-bleed live CameraX PreviewView
    AndroidView(
      factory = { ctx ->
        PreviewView(ctx).apply {
          scaleType = PreviewView.ScaleType.FILL_CENTER
          implementationMode = PreviewView.ImplementationMode.PERFORMANCE
          previewViewRef = this
        }
      },
      modifier = Modifier.fillMaxSize().testTag("camera_preview_view"),
    )

    // 2. 60-120 Hz spatial overlay (landmarks, draggable test square, luminous fingertip cursor)
    SpatialOverlayCanvas(
      renderState = viewModel.renderState,
      renderTick = { renderTick.longValue },
      modifier = Modifier.fillMaxSize(),
    )

    // 3. Top Spatial HUD bar (live FPS, latency, gesture state, camera switch, tuning toggle)
    TopSpatialHudBar(
      uiState = uiState,
      onSwitchCamera = viewModel::toggleCameraFacing,
      onToggleDebug = viewModel::toggleDebugPanel,
      modifier =
        Modifier.align(Alignment.TopCenter)
          .fillMaxWidth()
          .statusBarsPadding()
          .padding(horizontal = 12.dp, vertical = 10.dp),
    )

    // 4. Non-blocking model-missing or camera error status banner
    val showNotice =
      uiState.modelStatus == ModelStatus.MISSING_ASSET ||
        uiState.modelStatus == ModelStatus.ERROR ||
        uiState.cameraError != null

    if (showNotice && !uiState.isDebugPanelOpen) {
      StatusNoticeBanner(
        title =
          when {
            uiState.cameraError != null -> "Camera Unavailable"
            uiState.modelStatus == ModelStatus.MISSING_ASSET ->
              stringResource(R.string.model_missing_title)
            else -> "HandLandmarker Error"
          },
        message =
          uiState.cameraError
            ?: uiState.statusMessage
            ?: stringResource(R.string.model_missing_body),
        isWarning = uiState.modelStatus == ModelStatus.MISSING_ASSET,
        modifier =
          Modifier.align(Alignment.BottomCenter)
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 18.dp)
            .widthIn(max = 520.dp),
      )
    }

    // 5. Toggleable Debug & Tuning Overlay Panel (adaptive: side drawer on tablets/landscape, bottom sheet on portrait)
    if (isWideLayout) {
      AnimatedVisibility(
        visible = uiState.isDebugPanelOpen,
        enter = slideInHorizontally(initialOffsetX = { it }) + fadeIn(),
        exit = slideOutHorizontally(targetOffsetX = { it }) + fadeOut(),
        modifier =
          Modifier.align(Alignment.CenterEnd)
            .statusBarsPadding()
            .padding(top = 68.dp, end = 12.dp, bottom = 12.dp)
            .width(360.dp),
      ) {
        DebugTuningPanel(
          uiState = uiState,
          onClose = { viewModel.setDebugPanelOpen(false) },
          onResetDefaults = viewModel::resetTuningDefaults,
          onResetTestSquare = {
            viewModel.resetTestSquare(viewportSize.width.toFloat(), viewportSize.height.toFloat())
          },
          onToggleLandmarks = viewModel::toggleShowLandmarks,
          onToggleFilter = viewModel::toggleFilterEnabled,
          onMinCutoffChange = viewModel::updateMinCutoff,
          onBetaChange = viewModel::updateBeta,
          onPinchStartChange = viewModel::updatePinchStartThreshold,
          onPinchReleaseChange = viewModel::updatePinchReleaseThreshold,
          onPredictionStrengthChange = viewModel::updatePredictionStrength,
          onDetectionConfidenceChange = viewModel::updateDetectionConfidence,
          onTrackingConfidenceChange = viewModel::updateTrackingConfidence,
          onTrackingFpsCapChange = viewModel::updateTrackingFpsCap,
        )
      }
    } else {
      AnimatedVisibility(
        visible = uiState.isDebugPanelOpen,
        enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
        exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
        modifier =
          Modifier.align(Alignment.BottomCenter)
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 8.dp)
            .heightIn(max = panelMaxHeight),
      ) {
        DebugTuningPanel(
          uiState = uiState,
          onClose = { viewModel.setDebugPanelOpen(false) },
          onResetDefaults = viewModel::resetTuningDefaults,
          onResetTestSquare = {
            viewModel.resetTestSquare(viewportSize.width.toFloat(), viewportSize.height.toFloat())
          },
          onToggleLandmarks = viewModel::toggleShowLandmarks,
          onToggleFilter = viewModel::toggleFilterEnabled,
          onMinCutoffChange = viewModel::updateMinCutoff,
          onBetaChange = viewModel::updateBeta,
          onPinchStartChange = viewModel::updatePinchStartThreshold,
          onPinchReleaseChange = viewModel::updatePinchReleaseThreshold,
          onPredictionStrengthChange = viewModel::updatePredictionStrength,
          onDetectionConfidenceChange = viewModel::updateDetectionConfidence,
          onTrackingConfidenceChange = viewModel::updateTrackingConfidence,
          onTrackingFpsCapChange = viewModel::updateTrackingFpsCap,
        )
      }
    }
  }
}

@Composable
private fun TopSpatialHudBar(
  uiState: HandLabUiState,
  onSwitchCamera: () -> Unit,
  onToggleDebug: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val t = uiState.telemetry
  val stateColor =
    when (t.gestureState) {
      GestureState.IDLE -> SlateSilver
      GestureState.HOVER -> OpticalCyan
      GestureState.PINCH -> PinchMagenta
      GestureState.DRAG -> DragAmber
      GestureState.RELEASE -> PalmEmerald
    }

  Row(
    modifier = modifier,
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.SpaceBetween,
  ) {
    // Compact glass telemetry pill
    Surface(
      shape = RoundedCornerShape(18.dp),
      color = GlassScrim,
      modifier =
        Modifier.border(1.dp, GlassBorder, RoundedCornerShape(18.dp))
          .testTag("top_telemetry_pill"),
    ) {
      Row(
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        // Active gesture pill
        Row(verticalAlignment = Alignment.CenterVertically) {
          Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(stateColor))
          Spacer(modifier = Modifier.width(6.dp))
          Text(
            text = t.gestureState.name,
            style = MaterialTheme.typography.labelMedium,
            color = stateColor,
          )
        }

        Text(
          text =
            String.format(
              Locale.US,
              "T%.0f R%.0f",
              t.trackingFps,
              t.renderFps,
            ),
          style = MaterialTheme.typography.labelMedium,
          color = IceWhite,
        )

        Text(
          text = String.format(Locale.US, "%.0fms", t.latencyMs),
          style = MaterialTheme.typography.labelMedium,
          color = if (t.latencyMs <= 50f) PalmEmerald else DragAmber,
        )

        if (!uiState.config.filterEnabled) {
          Text(
            text = "RAW",
            style = MaterialTheme.typography.labelSmall,
            color = DragAmber,
          )
        } else if (t.isTwoHandPinching) {
          Text(
            text = "2H",
            style = MaterialTheme.typography.labelSmall,
            color = TwoHandViolet,
          )
        }
      }
    }

    // Action icon buttons (48dp touch targets)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      Surface(
        shape = CircleShape,
        color = GlassScrim,
        modifier = Modifier.border(1.dp, GlassBorder, CircleShape),
      ) {
        IconButton(
          onClick = onSwitchCamera,
          modifier = Modifier.size(48.dp).testTag("switch_camera_button"),
        ) {
          Icon(
            imageVector = Icons.Rounded.Cameraswitch,
            contentDescription = stringResource(R.string.switch_camera_cd),
            tint = IceWhite,
          )
        }
      }

      val debugBorder = if (uiState.isDebugPanelOpen) OpticalCyan else GlassBorder
      Surface(
        shape = CircleShape,
        color = if (uiState.isDebugPanelOpen) OpticalCyan.copy(alpha = 0.22f) else GlassScrim,
        modifier = Modifier.border(1.dp, debugBorder, CircleShape),
      ) {
        IconButton(
          onClick = onToggleDebug,
          modifier = Modifier.size(48.dp).testTag("toggle_debug_button"),
        ) {
          Icon(
            imageVector = Icons.Rounded.Tune,
            contentDescription = stringResource(R.string.toggle_debug_panel_cd),
            tint = if (uiState.isDebugPanelOpen) OpticalCyan else IceWhite,
          )
        }
      }
    }
  }
}

@Composable
private fun StatusNoticeBanner(
  title: String,
  message: String,
  isWarning: Boolean,
  modifier: Modifier = Modifier,
) {
  val accent = if (isWarning) DragAmber else ErrorCrimson
  Surface(
    shape = RoundedCornerShape(16.dp),
    color = GlassScrim,
    modifier =
      modifier
        .border(1.dp, accent.copy(alpha = 0.65f), RoundedCornerShape(16.dp))
        .testTag("status_notice_banner"),
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Icon(
        imageVector = Icons.Rounded.ErrorOutline,
        contentDescription = null,
        tint = accent,
        modifier = Modifier.size(22.dp),
      )
      Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(text = title, style = MaterialTheme.typography.titleSmall, color = accent)
        Text(text = message, style = MaterialTheme.typography.bodySmall, color = IceWhite)
      }
    }
  }
}

@Composable
private fun CameraPermissionScreen(
  showSettingsButton: Boolean,
  onRequestPermission: () -> Unit,
  onOpenSettings: () -> Unit,
) {
  Box(
    modifier =
      Modifier.fillMaxSize()
        .background(
          Brush.verticalGradient(
            colors = listOf(ObsidianVoid, ObsidianSurface, ObsidianVoid)
          )
        )
        .statusBarsPadding()
        .navigationBarsPadding()
        .padding(24.dp),
    contentAlignment = Alignment.Center,
  ) {
    Column(
      modifier =
        Modifier.widthIn(max = 400.dp)
          .clip(RoundedCornerShape(28.dp))
          .background(ObsidianContainer.copy(alpha = 0.72f))
          .border(1.dp, GlassBorder, RoundedCornerShape(28.dp))
          .padding(28.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
      Box(
        modifier =
          Modifier.size(68.dp)
            .clip(CircleShape)
            .background(OpticalCyan.copy(alpha = 0.14f))
            .border(1.5.dp, OpticalCyan.copy(alpha = 0.7f), CircleShape),
        contentAlignment = Alignment.Center,
      ) {
        Icon(
          imageVector = Icons.Rounded.PhotoCamera,
          contentDescription = null,
          tint = OpticalCyan,
          modifier = Modifier.size(32.dp),
        )
      }

      Text(
        text = stringResource(R.string.camera_permission_title),
        style = MaterialTheme.typography.headlineSmall,
        color = IceWhite,
        textAlign = TextAlign.Center,
      )

      Text(
        text = stringResource(R.string.camera_permission_rationale),
        style = MaterialTheme.typography.bodyMedium,
        color = SlateSilver,
        textAlign = TextAlign.Center,
      )

      Spacer(modifier = Modifier.height(4.dp))

      Button(
        onClick = onRequestPermission,
        modifier = Modifier.fillMaxWidth().height(50.dp).testTag("grant_camera_button"),
        shape = RoundedCornerShape(14.dp),
        colors =
          ButtonDefaults.buttonColors(
            containerColor = OpticalCyan,
            contentColor = ObsidianVoid,
          ),
      ) {
        Text(
          text = stringResource(R.string.grant_camera_permission),
          style = MaterialTheme.typography.titleSmall,
        )
      }

      if (showSettingsButton) {
        OutlinedButton(
          onClick = onOpenSettings,
          modifier = Modifier.fillMaxWidth().height(48.dp).testTag("open_settings_button"),
          shape = RoundedCornerShape(14.dp),
        ) {
          Text(
            text = stringResource(R.string.open_app_settings),
            style = MaterialTheme.typography.titleSmall,
            color = IceWhite,
          )
        }
      }
    }
  }
}
