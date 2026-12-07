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
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.R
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
import com.example.ui.theme.SlateSilver
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/**
 * Pure, button-free full-screen spatial workspace:
 * - Full-bleed live passthrough CameraX preview
 * - Floating 3D room-anchored Glass Windows (YouTube, Web Browser, Notes, and Settings app)
 * - 60-120 Hz zero-allocation hand landmarks & glowing spatial cursor overlay
 * - Gesture-summoned VisionOS App & Room Dock (Open Palm hold 0.45s or double-tap empty space)
 */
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

  BackHandler(enabled = uiState.isDockOpen) { viewModel.setDockOpen(false) }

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

  SpatialWorkspace(
    uiState = uiState,
    viewModel = viewModel,
  )
}

@Composable
private fun SpatialWorkspace(
  uiState: HandLabUiState,
  viewModel: HandLabViewModel,
) {
  val lifecycleOwner = LocalLifecycleOwner.current
  val density = LocalDensity.current

  var viewportSize by remember { mutableStateOf(IntSize.Zero) }
  var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }
  val renderTick = remember { mutableLongStateOf(0L) }
  val squareHalfSizePx = remember(density) { with(density) { 58.dp.toPx() } }

  // Brief non-interactive onboarding whisper on first launch, then fades away completely
  var showIntroWhisper by remember { mutableStateOf(true) }
  LaunchedEffect(Unit) {
    delay(4200L)
    showIntroWhisper = false
  }

  LaunchedEffect(previewViewRef, lifecycleOwner, uiState.useFrontCamera) {
    val pv = previewViewRef ?: return@LaunchedEffect
    viewModel.bindCamera(lifecycleOwner = lifecycleOwner, previewView = pv)
  }

  DisposableEffect(Unit) {
    viewModel.startSpatialSensors()
    onDispose {
      viewModel.stopSpatialSensors()
      viewModel.unbindCamera()
    }
  }

  // Independent 60-120 Hz display-refresh render & 3D projection loop
  LaunchedEffect(viewModel) {
    while (isActive) {
      withFrameNanos { frameTimeNanos ->
        val size = viewportSize
        if (size.width > 0 && size.height > 0) {
          viewModel.stepRenderFrame(
            frameTimeNanos = frameTimeNanos,
            viewWidth = size.width.toFloat(),
            viewHeight = size.height.toFloat(),
            density = density.density,
            squareHalfSizePx = squareHalfSizePx,
          )
          renderTick.longValue = frameTimeNanos
        }
      }
    }
  }

  val settingsCallbacks =
    remember(viewModel) {
      SettingsAppCallbacks(
        onToggleDesktopMode = viewModel::toggleDesktopMode,
        onSelectGlassStyle = viewModel::selectGlassStyle,
        onGlassOpacityChange = viewModel::updateGlassOpacity,
        onToggleSpatial3d = viewModel::toggleSpatial3d,
        onRecenter3dSpace = viewModel::recenter3dSpace,
        onWalkNudge = viewModel::walkNudge,
        onSelectRoom = viewModel::selectRoom,
        onAddRoom = viewModel::addRoom,
        onSwitchCamera = viewModel::toggleCameraFacing,
        onToggleAiHandAssist = viewModel::toggleAiHandAssist,
        onToggleAntiDip = viewModel::toggleAntiDip,
        onToggleErgonomicZone = viewModel::toggleErgonomicZone,
        onToggleSpatialSound = viewModel::toggleSpatialSound,
        onToggleCalibrationBox = viewModel::toggleCalibrationBox,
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
        onResetDefaults = viewModel::resetTuningDefaults,
      )
    }

  val activeRoomName =
    remember(uiState.rooms, uiState.activeRoomId) {
      uiState.rooms.firstOrNull { it.id == uiState.activeRoomId }?.name ?: "Room"
    }
  val activeRoomWindows =
    remember(uiState.windows, uiState.activeRoomId) {
      uiState.windows.filter { it.roomId == uiState.activeRoomId }
    }
  val windowCountsByRoom =
    remember(uiState.windows) {
      uiState.windows.groupingBy { it.roomId }.eachCount()
    }

  Box(
    modifier =
      Modifier.fillMaxSize()
        .background(ObsidianVoid)
        .onSizeChanged { viewportSize = it }
        // Zero-button background gesture: double-tap empty passthrough space to summon/hide Apps Dock
        .pointerInput(Unit) {
          detectTapGestures(onDoubleTap = { viewModel.toggleDock() })
        }
  ) {
    // 1. Full-bleed live CameraX passthrough preview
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

    // 2. Floating 3D-projected Glass App Windows (YouTube, Browser, Notes, Settings)
    for (win in activeRoomWindows) {
      val transform = uiState.projectedTransforms[win.id] ?: continue
      key(win.id) {
        FloatingSpatialWindow(
          window = win,
          transform = transform,
          roomName = activeRoomName,
          glassStyle = uiState.config.glassStyle,
          glassOpacity = uiState.config.glassOpacity,
          desktopModeEnabled = uiState.config.desktopModeEnabled,
          isFocused = uiState.focusedWindowId == win.id,
          isBeingDragged = uiState.draggingWindowId == win.id,
          hoveredTargetId = uiState.hoveredTargetId,
          touchBridge = viewModel.touchBridge,
          uiState = uiState,
          onFocus = { viewModel.focusWindow(win.id) },
          onClose = { viewModel.closeWindow(win.id) },
          onToggleWorldLock = { viewModel.toggleWindowWorldLock(win.id) },
          onAdjustDepthMeters = { delta -> viewModel.adjustWindowDepth(win.id, delta) },
          onTouchDragDelta = { dx, dy -> viewModel.dragWindowByScreenDelta(win.id, dx, dy) },
          onTouchResizeDelta = { dx, dy -> viewModel.resizeWindowByPixels(win.id, dx, dy) },
          onUpdateNoteText = { text -> viewModel.updateWindowNoteText(win.id, text) },
          onUpdateUrl = { url -> viewModel.updateWindowUrl(win.id, url) },
          settingsCallbacks = settingsCallbacks,
        )
      }
    }

    // 3. Gesture-summoned VisionOS Floating App & Room Dock (hidden by default -> zero screen buttons)
    AnimatedVisibility(
      visible = uiState.isDockOpen,
      enter = slideInVertically(initialOffsetY = { it / 2 }) + scaleIn(initialScale = 0.92f) + fadeIn(),
      exit = slideOutVertically(targetOffsetY = { it / 2 }) + scaleOut(targetScale = 0.92f) + fadeOut(),
      modifier =
        Modifier.align(Alignment.BottomCenter)
          .zIndex(950f)
          .padding(horizontal = 16.dp, vertical = 18.dp),
    ) {
      SpatialDockOverlay(
        rooms = uiState.rooms,
        activeRoomId = uiState.activeRoomId,
        windowCountsByRoom = windowCountsByRoom,
        glassStyle = uiState.config.glassStyle,
        glassOpacity = uiState.config.glassOpacity,
        hoveredTargetId = uiState.hoveredTargetId,
        touchBridge = viewModel.touchBridge,
        onLaunchApp = viewModel::launchApp,
        onSelectRoom = viewModel::selectRoom,
        onAddRoom = viewModel::addRoom,
        onRecenterSpace = viewModel::recenter3dSpace,
      )
    }

    // 4. Ephemeral first-launch hint (fades out automatically so screen stays 100% pure)
    AnimatedVisibility(
      visible = showIntroWhisper && !uiState.isDockOpen,
      enter = fadeIn(),
      exit = fadeOut(),
      modifier =
        Modifier.align(Alignment.BottomCenter)
          .zIndex(960f)
          .navigationBarsPadding()
          .padding(bottom = 22.dp),
    ) {
      Box(
        modifier =
          Modifier.clip(RoundedCornerShape(16.dp))
            .background(GlassScrim)
            .border(1.dp, GlassBorder, RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 8.dp)
      ) {
        Text(
          text = stringResource(R.string.dock_hint_open_palm),
          style = MaterialTheme.typography.labelMedium,
          color = IceWhite,
        )
      }
    }

    // 5. Non-blocking model-missing or camera error status banner (only shown if there is an error)
    val showNotice =
      uiState.modelStatus == ModelStatus.MISSING_ASSET ||
        uiState.modelStatus == ModelStatus.ERROR ||
        uiState.cameraError != null

    if (showNotice) {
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
          Modifier.align(Alignment.TopCenter)
            .zIndex(980f)
            .statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 16.dp)
            .widthIn(max = 520.dp),
      )
    }

    // 6. Topmost 60-120 Hz Spatial Overlay Canvas (hand landmarks, 3D edge radar, luminous cursor)
    SpatialOverlayCanvas(
      renderState = viewModel.renderState,
      renderTick = { renderTick.longValue },
      modifier = Modifier.fillMaxSize().zIndex(1000f),
    )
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
