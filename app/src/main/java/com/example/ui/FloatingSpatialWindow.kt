package com.example.ui

import android.annotation.SuppressLint
import android.graphics.Color as AndroidColor
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.NoteAlt
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import com.example.R
import com.example.spatial.GlassStyle
import com.example.spatial.ProjectedWindowTransform
import com.example.spatial.SpatialAppType
import com.example.spatial.SpatialProjectionMath
import com.example.spatial.SpatialTouchBridge
import com.example.spatial.SpatialWindowState
import com.example.ui.theme.DragAmber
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

private const val DESKTOP_USER_AGENT =
  "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

/**
 * Real-world 6DoF 3D floating glass display with:
 * - True 3D extruded glass thickness slab + specular angle sheen (no flat 2D sticker look)
 * - Full Desktop Mode for YouTube & Web Browser
 * - Physical 3D Back-of-Display frosted panel when you walk behind the screen!
 * - Push farther / pull closer (-Z / +Z) depth pills + VisionOS bottom grab bar
 */
@Composable
fun FloatingSpatialWindow(
  window: SpatialWindowState,
  transform: ProjectedWindowTransform,
  roomName: String,
  glassStyle: GlassStyle,
  glassOpacity: Float,
  desktopModeEnabled: Boolean,
  isFocused: Boolean,
  isBeingDragged: Boolean,
  hoveredTargetId: String?,
  touchBridge: SpatialTouchBridge,
  uiState: HandLabUiState,
  onFocus: () -> Unit,
  onClose: () -> Unit,
  onToggleWorldLock: () -> Unit,
  onAdjustDepthMeters: (Float) -> Unit,
  onTouchDragDelta: (Float, Float) -> Unit,
  onTouchResizeDelta: (Float, Float) -> Unit,
  onUpdateNoteText: (String) -> Unit,
  onUpdateUrl: (String) -> Unit,
  settingsCallbacks: SettingsAppCallbacks,
) {
  val density = LocalDensity.current.density
  val safeOpacity = glassOpacity.coerceIn(0.18f, 0.94f)
  val specularShift = SpatialProjectionMath.specularOffsetFraction(transform.rotationYDeg)

  val surfaceBrush =
    remember(glassStyle, safeOpacity, specularShift) {
      when (glassStyle) {
        GlassStyle.LIQUID_GLASS ->
          Brush.linearGradient(
            colors =
              listOf(
                Color(0xFF233958).copy(alpha = safeOpacity * 0.78f),
                Color(0xFF0A1220).copy(alpha = safeOpacity * 0.90f),
                Color(0xFF172842).copy(alpha = safeOpacity * 0.80f),
              )
          )
        GlassStyle.CRYSTAL_CLEAR ->
          Brush.verticalGradient(
            colors =
              listOf(
                Color(0xFFE0F7FF).copy(alpha = (safeOpacity * 0.22f).coerceAtMost(0.28f)),
                Color(0xFF0B1322).copy(alpha = (safeOpacity * 0.48f).coerceAtMost(0.56f)),
              )
          )
        GlassStyle.OBSIDIAN ->
          Brush.verticalGradient(
            colors =
              listOf(
                ObsidianSurface.copy(alpha = (safeOpacity + 0.14f).coerceAtMost(0.96f)),
                ObsidianVoid.copy(alpha = (safeOpacity + 0.18f).coerceAtMost(0.98f)),
              )
          )
      }
    }

  val rimBrush =
    remember(glassStyle, isFocused, isBeingDragged, transform.isViewingBack) {
      val topHighlight =
        when {
          transform.isViewingBack -> SlateSilver.copy(alpha = 0.7f)
          isBeingDragged -> PinchMagenta.copy(alpha = 0.95f)
          isFocused -> OpticalCyan.copy(alpha = 0.90f)
          glassStyle == GlassStyle.CRYSTAL_CLEAR -> Color.White.copy(alpha = 0.70f)
          else -> Color(0xFFBDE8FF).copy(alpha = 0.50f)
        }
      val bottomRim =
        when {
          isBeingDragged -> DragAmber.copy(alpha = 0.75f)
          else -> Color.White.copy(alpha = 0.16f)
        }
      Brush.verticalGradient(listOf(topHighlight, bottomRim))
    }

  val totalWidthDp = window.widthDp.dp
  val totalHeightDp = window.heightDp.dp
  val grabBarHeightDp = 32.dp

  // Parallax offset for the 3D extruded glass back-slab (creates genuine 3D physical thickness!)
  val extrudeX = (-transform.rotationYDeg * 0.24f).coerceIn(-12f, 12f).dp
  val extrudeY = (transform.rotationXDeg * 0.22f + 4f).coerceIn(-8f, 12f).dp

  val translationX = transform.centerX - transform.widthPx * 0.5f
  val translationY = transform.centerY - transform.heightPx * 0.5f
  val visibleAlpha = if (transform.isVisibleInFront) transform.alpha else 0f
  val frontInteractive = transform.isVisibleInFront && !transform.isViewingBack

  Box(
    modifier =
      Modifier.zIndex(window.zIndex)
        .graphicsLayer {
          this.translationX = translationX
          this.translationY = translationY
          this.scaleX = transform.scale
          this.scaleY = transform.scale
          this.rotationY = transform.rotationYDeg
          this.rotationX = transform.rotationXDeg
          this.cameraDistance = 12f * density
          this.alpha = visibleAlpha
        }
        .width(totalWidthDp)
        .testTag("spatial_window_${window.id}")
  ) {
    Column(
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      // 3D Layered Display Chassis
      Box(modifier = Modifier.fillMaxWidth().height(totalHeightDp)) {
        // Layer A: Extruded 3D Glass Thickness & Volumetric Drop Shadow Slab
        Box(
          modifier =
            Modifier.matchParentSize()
              .offset(x = extrudeX, y = extrudeY)
              .clip(RoundedCornerShape(24.dp))
              .background(
                Brush.linearGradient(
                  listOf(
                    ObsidianVoid.copy(alpha = 0.72f),
                    OpticalCyan.copy(alpha = 0.16f),
                    ObsidianVoid.copy(alpha = 0.78f),
                  )
                )
              )
              .border(1.2.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(24.dp))
        )

        // Layer B: Front Interactive Display Surface (kept mounted so YouTube never reloads when walking behind!)
        Column(
          modifier =
            Modifier.matchParentSize()
              .alpha(if (transform.isViewingBack) 0f else 1f)
              .clip(RoundedCornerShape(24.dp))
              .background(surfaceBrush)
              .border(
                width = if (isBeingDragged || isFocused) 1.6.dp else 1.dp,
                brush = rimBrush,
                shape = RoundedCornerShape(24.dp),
              )
              .clickable(enabled = frontInteractive, onClick = onFocus)
        ) {
          WindowHeaderBar(
            window = window,
            roomName = roomName,
            distanceMeters = transform.distanceMeters,
            hoveredTargetId = hoveredTargetId,
            touchBridge = touchBridge,
            isVisible = frontInteractive,
            onToggleWorldLock = onToggleWorldLock,
            onClose = onClose,
          )

          Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when (window.appType) {
              SpatialAppType.YOUTUBE,
              SpatialAppType.BROWSER -> {
                SpatialWebViewContent(
                  window = window,
                  desktopModeEnabled = desktopModeEnabled,
                  isVisible = frontInteractive,
                  touchBridge = touchBridge,
                  hoveredTargetId = hoveredTargetId,
                  onUrlChanged = onUpdateUrl,
                )
              }
              SpatialAppType.NOTES -> {
                SpatialNotesContent(
                  text = window.noteText,
                  onTextChange = onUpdateNoteText,
                )
              }
              SpatialAppType.SETTINGS -> {
                SettingsAppContent(
                  windowId = window.id,
                  windowZIndex = window.zIndex,
                  uiState = uiState,
                  touchBridge = touchBridge,
                  hoveredTargetId = hoveredTargetId,
                  callbacks = settingsCallbacks,
                )
              }
            }
          }
        }

        // Layer C: Physical 3D Back-of-Display Chassis (visible when user walks BEHIND the screen!)
        if (transform.isViewingBack) {
          SpatialBackDisplayChassis(
            title = window.title,
            roomName = roomName,
            distanceMeters = transform.distanceMeters,
            modifier = Modifier.matchParentSize(),
          )
        }
      }

      // VisionOS Bottom Spatial Control Bar: Close · Push Closer (-) · Grab Bar · Push Further (+) · Resize
      Row(
        modifier = Modifier.fillMaxWidth().height(grabBarHeightDp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        val closePillId = "${window.id}:bottom_close"
        val closeHovered = hoveredTargetId == closePillId
        Box(
          modifier =
            Modifier.size(26.dp)
              .clip(CircleShape)
              .background(
                if (closeHovered) PinchMagenta.copy(alpha = 0.85f)
                else ObsidianVoid.copy(alpha = 0.56f)
              )
              .border(1.dp, if (closeHovered) IceWhite else Color.White.copy(alpha = 0.35f), CircleShape)
              .spatialPinchTarget(
                id = closePillId,
                touchBridge = touchBridge,
                zIndex = window.zIndex + 3f,
                enabled = transform.isVisibleInFront,
                onPinchClick = onClose,
              )
              .clickable(onClick = onClose),
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            imageVector = Icons.Rounded.Close,
            contentDescription = stringResource(R.string.close_window_cd),
            tint = IceWhite,
            modifier = Modifier.size(14.dp),
          )
        }

        Spacer(modifier = Modifier.width(8.dp))

        // Pull Closer (-0.35m)
        val pullId = "${window.id}:depth_closer"
        val pullHovered = hoveredTargetId == pullId
        Box(
          modifier =
            Modifier.size(26.dp)
              .clip(CircleShape)
              .background(if (pullHovered) PalmEmerald.copy(alpha = 0.6f) else ObsidianVoid.copy(alpha = 0.56f))
              .border(1.dp, if (pullHovered) IceWhite else PalmEmerald.copy(alpha = 0.6f), CircleShape)
              .spatialPinchTarget(
                id = pullId,
                touchBridge = touchBridge,
                zIndex = window.zIndex + 3f,
                enabled = transform.isVisibleInFront,
                onPinchClick = { onAdjustDepthMeters(-0.35f) },
              )
              .clickable { onAdjustDepthMeters(-0.35f) },
          contentAlignment = Alignment.Center,
        ) {
          Icon(Icons.Rounded.Remove, contentDescription = "Pull screen closer", tint = IceWhite, modifier = Modifier.size(14.dp))
        }

        Spacer(modifier = Modifier.width(10.dp))

        // VisionOS translucent spatial move bar (drag in 3D space)
        val barColor =
          when {
            isBeingDragged -> PinchMagenta
            isFocused -> Color.White.copy(alpha = 0.88f)
            else -> Color.White.copy(alpha = 0.55f)
          }
        Box(
          modifier =
            Modifier.width(108.dp)
              .height(24.dp)
              .pointerInput(window.id) {
                detectDragGestures { change, dragAmount ->
                  change.consume()
                  onFocus()
                  onTouchDragDelta(dragAmount.x, dragAmount.y)
                }
              },
          contentAlignment = Alignment.Center,
        ) {
          Box(
            modifier =
              Modifier.width(92.dp)
                .height(6.dp)
                .clip(CircleShape)
                .background(barColor)
          )
        }

        Spacer(modifier = Modifier.width(10.dp))

        // Push Farther Back (+0.35m)
        val pushId = "${window.id}:depth_farther"
        val pushHovered = hoveredTargetId == pushId
        Box(
          modifier =
            Modifier.size(26.dp)
              .clip(CircleShape)
              .background(if (pushHovered) OpticalCyan.copy(alpha = 0.6f) else ObsidianVoid.copy(alpha = 0.56f))
              .border(1.dp, if (pushHovered) IceWhite else OpticalCyan.copy(alpha = 0.6f), CircleShape)
              .spatialPinchTarget(
                id = pushId,
                touchBridge = touchBridge,
                zIndex = window.zIndex + 3f,
                enabled = transform.isVisibleInFront,
                onPinchClick = { onAdjustDepthMeters(0.35f) },
              )
              .clickable { onAdjustDepthMeters(0.35f) },
          contentAlignment = Alignment.Center,
        ) {
          Icon(Icons.Rounded.Add, contentDescription = "Push screen farther", tint = IceWhite, modifier = Modifier.size(14.dp))
        }

        Spacer(modifier = Modifier.width(8.dp))

        // Corner resize pill (touch-drag or two-hand pinch)
        Box(
          modifier =
            Modifier.size(26.dp)
              .clip(CircleShape)
              .background(ObsidianVoid.copy(alpha = 0.56f))
              .border(1.dp, TwoHandViolet.copy(alpha = 0.65f), CircleShape)
              .pointerInput(window.id) {
                detectDragGestures { change, dragAmount ->
                  change.consume()
                  onFocus()
                  onTouchResizeDelta(dragAmount.x, dragAmount.y)
                }
              },
          contentAlignment = Alignment.Center,
        ) {
          Box(
            modifier =
              Modifier.size(8.dp)
                .clip(RoundedCornerShape(2.dp))
                .border(1.5.dp, TwoHandViolet, RoundedCornerShape(2.dp))
          )
        }
      }
    }
  }
}

@Composable
private fun SpatialBackDisplayChassis(
  title: String,
  roomName: String,
  distanceMeters: Float,
  modifier: Modifier = Modifier,
) {
  Box(
    modifier =
      modifier
        .clip(RoundedCornerShape(24.dp))
        .background(
          Brush.linearGradient(
            listOf(
              Color(0xCC1A2333),
              Color(0xDD0B101A),
              Color(0xCC1E293B),
            )
          )
        )
        .border(
          1.5.dp,
          Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.55f), OpticalCyan.copy(alpha = 0.25f))),
          RoundedCornerShape(24.dp),
        ),
    contentAlignment = Alignment.Center,
  ) {
    Column(
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(8.dp),
      modifier = Modifier.padding(20.dp),
    ) {
      // Glowing spatial spine emblem on rear glass chassis
      Box(
        modifier =
          Modifier.width(64.dp)
            .height(5.dp)
            .clip(CircleShape)
            .background(OpticalCyan.copy(alpha = 0.8f))
      )
      Text(
        text = "BACK OF 3D DISPLAY",
        style = MaterialTheme.typography.labelMedium,
        color = OpticalCyan,
      )
      Text(
        text = String.format(Locale.US, "%s · %s · %.1fm", title, roomName, distanceMeters),
        style = MaterialTheme.typography.titleSmall,
        color = IceWhite,
      )
      Text(
        text = "Anchored in real 3D space · Walk around to view front",
        style = MaterialTheme.typography.labelSmall,
        color = SlateSilver,
      )
    }
  }
}

@Composable
private fun WindowHeaderBar(
  window: SpatialWindowState,
  roomName: String,
  distanceMeters: Float,
  hoveredTargetId: String?,
  touchBridge: SpatialTouchBridge,
  isVisible: Boolean,
  onToggleWorldLock: () -> Unit,
  onClose: () -> Unit,
) {
  val appIcon =
    when (window.appType) {
      SpatialAppType.YOUTUBE -> Icons.Rounded.PlayCircle
      SpatialAppType.BROWSER -> Icons.Rounded.Language
      SpatialAppType.NOTES -> Icons.Rounded.NoteAlt
      SpatialAppType.SETTINGS -> Icons.Rounded.Tune
    }
  val iconTint =
    when (window.appType) {
      SpatialAppType.YOUTUBE -> PinchMagenta
      SpatialAppType.BROWSER -> OpticalCyan
      SpatialAppType.NOTES -> DragAmber
      SpatialAppType.SETTINGS -> TwoHandViolet
    }

  Row(
    modifier =
      Modifier.fillMaxWidth()
        .background(Color.White.copy(alpha = 0.07f))
        .padding(horizontal = 12.dp, vertical = 7.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.SpaceBetween,
  ) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Icon(appIcon, contentDescription = null, tint = iconTint, modifier = Modifier.size(17.dp))
      Text(window.title, style = MaterialTheme.typography.titleSmall, color = IceWhite, maxLines = 1)
      Box(
        modifier =
          Modifier.clip(RoundedCornerShape(8.dp))
            .background(ObsidianVoid.copy(alpha = 0.48f))
            .padding(horizontal = 6.dp, vertical = 2.dp)
      ) {
        Text(
          text =
            if (window.isWorldLocked) {
              String.format(Locale.US, "%s · %.1fm", roomName, distanceMeters)
            } else {
              "FOLLOW"
            },
          style = MaterialTheme.typography.labelSmall,
          color = if (window.isWorldLocked) OpticalCyan else DragAmber,
        )
      }
    }

    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
      val pinId = "${window.id}:pin"
      val pinHovered = hoveredTargetId == pinId
      Box(
        modifier =
          Modifier.size(26.dp)
            .clip(CircleShape)
            .background(
              when {
                pinHovered -> OpticalCyan.copy(alpha = 0.4f)
                window.isWorldLocked -> OpticalCyan.copy(alpha = 0.18f)
                else -> ObsidianContainer.copy(alpha = 0.55f)
              }
            )
            .spatialPinchTarget(
              id = pinId,
              touchBridge = touchBridge,
              zIndex = window.zIndex + 3f,
              enabled = isVisible,
              onPinchClick = onToggleWorldLock,
            )
            .clickable(onClick = onToggleWorldLock),
        contentAlignment = Alignment.Center,
      ) {
        Icon(
          imageVector = Icons.Rounded.PushPin,
          contentDescription = stringResource(R.string.pin_window_cd),
          tint = if (window.isWorldLocked) OpticalCyan else SlateSilver,
          modifier = Modifier.size(13.dp),
        )
      }

      val closeId = "${window.id}:close"
      val closeHovered = hoveredTargetId == closeId
      Box(
        modifier =
          Modifier.size(26.dp)
            .clip(CircleShape)
            .background(if (closeHovered) PinchMagenta.copy(alpha = 0.7f) else ObsidianContainer.copy(alpha = 0.55f))
            .spatialPinchTarget(
              id = closeId,
              touchBridge = touchBridge,
              zIndex = window.zIndex + 3f,
              enabled = isVisible,
              onPinchClick = onClose,
            )
            .clickable(onClick = onClose),
        contentAlignment = Alignment.Center,
      ) {
        Icon(
          imageVector = Icons.Rounded.Close,
          contentDescription = stringResource(R.string.close_window_cd),
          tint = IceWhite,
          modifier = Modifier.size(13.dp),
        )
      }
    }
  }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun SpatialWebViewContent(
  window: SpatialWindowState,
  desktopModeEnabled: Boolean,
  isVisible: Boolean,
  touchBridge: SpatialTouchBridge,
  hoveredTargetId: String?,
  onUrlChanged: (String) -> Unit,
) {
  var webViewRef by remember(window.id) { mutableStateOf<WebView?>(null) }
  val homeUrl =
    if (window.appType == SpatialAppType.YOUTUBE) {
      if (desktopModeEnabled) "https://www.youtube.com/?app=desktop" else "https://m.youtube.com"
    } else {
      "https://www.google.com"
    }
  val initialUrl = window.url.ifBlank { homeUrl }

  // Dynamically apply Desktop Mode User-Agent & zoom density whenever toggled in Settings
  LaunchedEffect(webViewRef, desktopModeEnabled) {
    val wv = webViewRef ?: return@LaunchedEffect
    if (desktopModeEnabled) {
      wv.settings.userAgentString = DESKTOP_USER_AGENT
      wv.settings.useWideViewPort = true
      wv.settings.loadWithOverviewMode = true
      wv.setInitialScale(62)
    } else {
      wv.settings.userAgentString = null
      wv.setInitialScale(0)
    }
  }

  DisposableEffect(window.id) {
    onDispose {
      touchBridge.unregisterWebView(window.id)
      webViewRef?.apply {
        stopLoading()
        destroy()
      }
      webViewRef = null
    }
  }

  Column(modifier = Modifier.fillMaxSize()) {
    Row(
      modifier =
        Modifier.fillMaxWidth()
          .background(ObsidianVoid.copy(alpha = 0.44f))
          .padding(horizontal = 10.dp, vertical = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      val backId = "${window.id}:web_back"
      MiniWebButton(
        id = backId,
        icon = Icons.AutoMirrored.Rounded.ArrowBack,
        hovered = hoveredTargetId == backId,
        touchBridge = touchBridge,
        zIndex = window.zIndex + 2f,
        enabled = isVisible,
        onClick = { webViewRef?.takeIf { it.canGoBack() }?.goBack() },
      )
      val homeId = "${window.id}:web_home"
      MiniWebButton(
        id = homeId,
        icon = Icons.Rounded.Home,
        hovered = hoveredTargetId == homeId,
        touchBridge = touchBridge,
        zIndex = window.zIndex + 2f,
        enabled = isVisible,
        onClick = { webViewRef?.loadUrl(homeUrl) },
      )
      val reloadId = "${window.id}:web_reload"
      MiniWebButton(
        id = reloadId,
        icon = Icons.Rounded.Refresh,
        hovered = hoveredTargetId == reloadId,
        touchBridge = touchBridge,
        zIndex = window.zIndex + 2f,
        enabled = isVisible,
        onClick = { webViewRef?.reload() },
      )

      if (window.appType == SpatialAppType.BROWSER) {
        val wikiId = "${window.id}:web_wiki"
        QuickLinkPill(
          id = wikiId,
          label = "Wiki",
          hovered = hoveredTargetId == wikiId,
          touchBridge = touchBridge,
          zIndex = window.zIndex + 2f,
          enabled = isVisible,
          onClick = { webViewRef?.loadUrl("https://en.wikipedia.org") },
        )
        val ytId = "${window.id}:web_yt"
        QuickLinkPill(
          id = ytId,
          label = "YouTube",
          hovered = hoveredTargetId == ytId,
          touchBridge = touchBridge,
          zIndex = window.zIndex + 2f,
          enabled = isVisible,
          onClick = { webViewRef?.loadUrl("https://www.youtube.com/?app=desktop") },
        )
      } else {
        Text(
          text = if (desktopModeEnabled) "DESKTOP · Pinch=Click · 2x Pinch=Scroll" else "Pinch=Click · 2x Pinch=Scroll",
          style = MaterialTheme.typography.labelSmall,
          color = SlateSilver,
          maxLines = 1,
        )
      }
    }

    AndroidView(
      factory = { context ->
        WebView(context).apply {
          layoutParams =
            ViewGroup.LayoutParams(
              ViewGroup.LayoutParams.MATCH_PARENT,
              ViewGroup.LayoutParams.MATCH_PARENT,
            )
          setBackgroundColor(AndroidColor.TRANSPARENT)
          settings.javaScriptEnabled = true
          settings.domStorageEnabled = true
          settings.mediaPlaybackRequiresUserGesture = false
          settings.loadWithOverviewMode = true
          settings.useWideViewPort = true
          settings.builtInZoomControls = false
          settings.cacheMode = WebSettings.LOAD_DEFAULT
          if (desktopModeEnabled) {
            settings.userAgentString = DESKTOP_USER_AGENT
            setInitialScale(62)
          }
          webChromeClient = WebChromeClient()
          webViewClient =
            object : WebViewClient() {
              override fun onPageFinished(view: WebView?, url: String?) {
                if (!url.isNullOrBlank()) {
                  onUrlChanged(url)
                }
              }
            }
          loadUrl(initialUrl)
          webViewRef = this
          touchBridge.registerWebView(window.id, this)
        }
      },
      modifier =
        Modifier.weight(1f)
          .fillMaxWidth()
          .clip(RoundedCornerShape(bottomStart = 22.dp, bottomEnd = 22.dp))
          .onGloballyPositioned { coords ->
            if (isVisible) {
              val r = coords.boundsInRoot()
              touchBridge.updateWebViewBounds(window.id, r.left, r.top, r.right, r.bottom)
            } else {
              touchBridge.updateWebViewBounds(window.id, 0f, 0f, 0f, 0f)
            }
          },
    )
  }
}

@Composable
private fun MiniWebButton(
  id: String,
  icon: androidx.compose.ui.graphics.vector.ImageVector,
  hovered: Boolean,
  touchBridge: SpatialTouchBridge,
  zIndex: Float,
  enabled: Boolean,
  onClick: () -> Unit,
) {
  Box(
    modifier =
      Modifier.size(26.dp)
        .clip(CircleShape)
        .background(if (hovered) OpticalCyan.copy(alpha = 0.35f) else Color.White.copy(alpha = 0.08f))
        .spatialPinchTarget(
          id = id,
          touchBridge = touchBridge,
          zIndex = zIndex,
          enabled = enabled,
          onPinchClick = onClick,
        )
        .clickable(onClick = onClick),
    contentAlignment = Alignment.Center,
  ) {
    Icon(icon, contentDescription = null, tint = if (hovered) OpticalCyan else IceWhite, modifier = Modifier.size(14.dp))
  }
}

@Composable
private fun QuickLinkPill(
  id: String,
  label: String,
  hovered: Boolean,
  touchBridge: SpatialTouchBridge,
  zIndex: Float,
  enabled: Boolean,
  onClick: () -> Unit,
) {
  Box(
    modifier =
      Modifier.clip(RoundedCornerShape(8.dp))
        .background(if (hovered) OpticalCyan.copy(alpha = 0.3f) else Color.White.copy(alpha = 0.08f))
        .spatialPinchTarget(
          id = id,
          touchBridge = touchBridge,
          zIndex = zIndex,
          enabled = enabled,
          onPinchClick = onClick,
        )
        .clickable(onClick = onClick)
        .padding(horizontal = 8.dp, vertical = 4.dp)
  ) {
    Text(text = label, style = MaterialTheme.typography.labelSmall, color = IceWhite)
  }
}

@Composable
private fun SpatialNotesContent(
  text: String,
  onTextChange: (String) -> Unit,
) {
  Box(modifier = Modifier.fillMaxSize().padding(14.dp)) {
    BasicTextField(
      value = text,
      onValueChange = onTextChange,
      textStyle = MaterialTheme.typography.bodyMedium.copy(color = IceWhite),
      cursorBrush = SolidColor(OpticalCyan),
      modifier = Modifier.fillMaxSize(),
      decorationBox = { inner ->
        if (text.isEmpty()) {
          Text(
            text = "Pin this 3D glass note anywhere in your room...",
            style = MaterialTheme.typography.bodyMedium,
            color = SlateSilver.copy(alpha = 0.7f),
          )
        }
        inner()
      },
    )
  }
}

data class SettingsAppCallbacks(
  val onToggleDesktopMode: () -> Unit,
  val onSelectGlassStyle: (GlassStyle) -> Unit,
  val onGlassOpacityChange: (Float) -> Unit,
  val onToggleSpatial3d: () -> Unit,
  val onRecenter3dSpace: () -> Unit,
  val onWalkNudge: (Float) -> Unit,
  val onSelectRoom: (String) -> Unit,
  val onAddRoom: () -> Unit,
  val onSwitchCamera: () -> Unit,
  val onToggleAiHandAssist: () -> Unit,
  val onToggleAntiDip: () -> Unit,
  val onToggleErgonomicZone: () -> Unit,
  val onToggleSpatialSound: () -> Unit,
  val onToggleCalibrationBox: () -> Unit,
  val onToggleLandmarks: () -> Unit,
  val onToggleFilter: () -> Unit,
  val onMinCutoffChange: (Float) -> Unit,
  val onBetaChange: (Float) -> Unit,
  val onPinchStartChange: (Float) -> Unit,
  val onPinchReleaseChange: (Float) -> Unit,
  val onPredictionStrengthChange: (Float) -> Unit,
  val onDetectionConfidenceChange: (Float) -> Unit,
  val onTrackingConfidenceChange: (Float) -> Unit,
  val onTrackingFpsCapChange: (Int) -> Unit,
  val onResetDefaults: () -> Unit,
)
