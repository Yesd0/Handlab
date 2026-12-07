package com.example.ui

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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.NoteAlt
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.spatial.GlassStyle
import com.example.spatial.SpatialAppType
import com.example.spatial.SpatialRoom
import com.example.spatial.SpatialTouchBridge
import com.example.ui.theme.DragAmber
import com.example.ui.theme.GlassBorder
import com.example.ui.theme.IceWhite
import com.example.ui.theme.ObsidianContainer
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.ObsidianVoid
import com.example.ui.theme.OpticalCyan
import com.example.ui.theme.PalmEmerald
import com.example.ui.theme.PinchMagenta
import com.example.ui.theme.SlateSilver
import com.example.ui.theme.TwoHandViolet

/**
 * VisionOS-inspired floating Spatial App & Room Launcher Dock.
 * Summoned purely via gesture (hold Open Palm 0.45s) or double-tapping empty passthrough space,
 * keeping the main 3D display screen completely free of permanent buttons.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SpatialDockOverlay(
  rooms: List<SpatialRoom>,
  activeRoomId: String,
  windowCountsByRoom: Map<String, Int>,
  glassStyle: GlassStyle,
  glassOpacity: Float,
  hoveredTargetId: String?,
  touchBridge: SpatialTouchBridge,
  onLaunchApp: (SpatialAppType) -> Unit,
  onSelectRoom: (String) -> Unit,
  onAddRoom: () -> Unit,
  onRecenterSpace: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val safeOpacity = glassOpacity.coerceIn(0.22f, 0.92f)
  val dockBrush =
    when (glassStyle) {
      GlassStyle.LIQUID_GLASS ->
        Brush.verticalGradient(
          listOf(
            Color(0xFF213552).copy(alpha = safeOpacity * 0.84f),
            Color(0xFF0A101E).copy(alpha = safeOpacity * 0.92f),
          )
        )
      GlassStyle.CRYSTAL_CLEAR ->
        Brush.verticalGradient(
          listOf(
            Color(0xFFDFF7FF).copy(alpha = 0.24f),
            Color(0xFF0B1322).copy(alpha = 0.56f),
          )
        )
      GlassStyle.OBSIDIAN ->
        Brush.verticalGradient(
          listOf(
            ObsidianSurface.copy(alpha = 0.92f),
            ObsidianVoid.copy(alpha = 0.96f),
          )
        )
    }

  val dockZ = 950f

  Column(
    modifier =
      modifier
        .navigationBarsPadding()
        .widthIn(max = 420.dp)
        .clip(RoundedCornerShape(30.dp))
        .background(dockBrush)
        .border(
          width = 1.2.dp,
          brush = Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.55f), GlassBorder)),
          shape = RoundedCornerShape(30.dp),
        )
        .padding(horizontal = 18.dp, vertical = 14.dp)
        .testTag("spatial_dock_overlay"),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    // Room Spaces row (place different screens in different rooms)
    FlowRow(
      horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      rooms.forEach { room ->
        val id = "dock:room:${room.id}"
        val selected = room.id == activeRoomId
        val hovered = hoveredTargetId == id
        val count = windowCountsByRoom[room.id] ?: 0
        Box(
          modifier =
            Modifier.clip(RoundedCornerShape(14.dp))
              .background(
                when {
                  hovered -> TwoHandViolet.copy(alpha = 0.38f)
                  selected -> TwoHandViolet.copy(alpha = 0.24f)
                  else -> ObsidianContainer.copy(alpha = 0.52f)
                }
              )
              .border(
                1.dp,
                when {
                  hovered -> IceWhite
                  selected -> TwoHandViolet.copy(alpha = 0.85f)
                  else -> GlassBorder.copy(alpha = 0.45f)
                },
                RoundedCornerShape(14.dp),
              )
              .spatialPinchTarget(
                id = id,
                touchBridge = touchBridge,
                zIndex = dockZ,
                onPinchClick = { onSelectRoom(room.id) },
              )
              .clickable { onSelectRoom(room.id) }
              .padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
          Text(
            text = "${room.name} · $count",
            style = MaterialTheme.typography.labelMedium,
            color = if (selected || hovered) IceWhite else SlateSilver,
          )
        }
      }

      // Add new room pill
      val addRoomId = "dock:add_room"
      val addHovered = hoveredTargetId == addRoomId
      Row(
        modifier =
          Modifier.clip(RoundedCornerShape(14.dp))
            .background(if (addHovered) PalmEmerald.copy(alpha = 0.32f) else ObsidianContainer.copy(alpha = 0.52f))
            .border(1.dp, if (addHovered) IceWhite else PalmEmerald.copy(alpha = 0.6f), RoundedCornerShape(14.dp))
            .spatialPinchTarget(
              id = addRoomId,
              touchBridge = touchBridge,
              zIndex = dockZ,
              onPinchClick = onAddRoom,
            )
            .clickable(onClick = onAddRoom)
            .padding(horizontal = 9.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        Icon(Icons.Rounded.Add, contentDescription = null, tint = PalmEmerald, modifier = Modifier.size(14.dp))
        Text("Room", style = MaterialTheme.typography.labelMedium, color = IceWhite)
      }

      // Recenter 3D space pill
      val recenterId = "dock:recenter"
      val recenterHovered = hoveredTargetId == recenterId
      Row(
        modifier =
          Modifier.clip(RoundedCornerShape(14.dp))
            .background(if (recenterHovered) OpticalCyan.copy(alpha = 0.32f) else ObsidianContainer.copy(alpha = 0.52f))
            .border(1.dp, if (recenterHovered) IceWhite else OpticalCyan.copy(alpha = 0.6f), RoundedCornerShape(14.dp))
            .spatialPinchTarget(
              id = recenterId,
              touchBridge = touchBridge,
              zIndex = dockZ,
              onPinchClick = onRecenterSpace,
            )
            .clickable(onClick = onRecenterSpace)
            .padding(horizontal = 9.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        Icon(Icons.Rounded.CenterFocusStrong, contentDescription = null, tint = OpticalCyan, modifier = Modifier.size(14.dp))
        Text("3D Center", style = MaterialTheme.typography.labelMedium, color = IceWhite)
      }
    }

    // Main spatial app orbs
    Row(
      horizontalArrangement = Arrangement.spacedBy(16.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      DockAppOrb(
        id = "dock:app:youtube",
        label = "YouTube",
        icon = Icons.Rounded.PlayCircle,
        accent = PinchMagenta,
        hovered = hoveredTargetId == "dock:app:youtube",
        touchBridge = touchBridge,
        zIndex = dockZ,
        onClick = { onLaunchApp(SpatialAppType.YOUTUBE) },
      )
      DockAppOrb(
        id = "dock:app:browser",
        label = "Web",
        icon = Icons.Rounded.Language,
        accent = OpticalCyan,
        hovered = hoveredTargetId == "dock:app:browser",
        touchBridge = touchBridge,
        zIndex = dockZ,
        onClick = { onLaunchApp(SpatialAppType.BROWSER) },
      )
      DockAppOrb(
        id = "dock:app:notes",
        label = "Notes",
        icon = Icons.Rounded.NoteAlt,
        accent = DragAmber,
        hovered = hoveredTargetId == "dock:app:notes",
        touchBridge = touchBridge,
        zIndex = dockZ,
        onClick = { onLaunchApp(SpatialAppType.NOTES) },
      )
      DockAppOrb(
        id = "dock:app:settings",
        label = "Settings",
        icon = Icons.Rounded.Tune,
        accent = TwoHandViolet,
        hovered = hoveredTargetId == "dock:app:settings",
        touchBridge = touchBridge,
        zIndex = dockZ,
        onClick = { onLaunchApp(SpatialAppType.SETTINGS) },
      )
    }

    Text(
      text = "Hold Open Hand 5s to toggle · Pinch = Click · Double-Pinch = Scroll",
      style = MaterialTheme.typography.labelSmall,
      color = SlateSilver.copy(alpha = 0.85f),
    )
  }
}

@Composable
private fun DockAppOrb(
  id: String,
  label: String,
  icon: ImageVector,
  accent: Color,
  hovered: Boolean,
  touchBridge: SpatialTouchBridge,
  zIndex: Float,
  onClick: () -> Unit,
) {
  Column(
    horizontalAlignment = Alignment.CenterHorizontally,
    modifier =
      Modifier.spatialPinchTarget(
          id = id,
          touchBridge = touchBridge,
          zIndex = zIndex,
          onPinchClick = onClick,
        )
        .clickable(onClick = onClick)
        .testTag(id),
  ) {
    Box(
      modifier =
        Modifier.size(56.dp)
          .clip(CircleShape)
          .background(
            Brush.radialGradient(
              listOf(
                accent.copy(alpha = if (hovered) 0.55f else 0.28f),
                ObsidianContainer.copy(alpha = 0.85f),
              )
            )
          )
          .border(
            width = if (hovered) 2.dp else 1.2.dp,
            color = if (hovered) IceWhite else accent.copy(alpha = 0.78f),
            shape = CircleShape,
          ),
      contentAlignment = Alignment.Center,
    ) {
      Icon(
        imageVector = icon,
        contentDescription = label,
        tint = if (hovered) IceWhite else accent,
        modifier = Modifier.size(28.dp),
      )
    }
    Spacer(modifier = Modifier.height(5.dp))
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      color = if (hovered) IceWhite else SlateSilver,
    )
  }
}
