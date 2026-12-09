package com.tdrive

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Screens can hide the floating bar while they show their own bottom bar (selection actions, paste bar). */
object Dock {
    var hidden by mutableStateOf(false)
    /** Full-screen viewers and dialogs (photo viewer, search, pickers) count themselves in here while they are open. */
    var overlays by mutableIntStateOf(0)
    /** While scrolling down only the search pill and a small round button stay; the button (or scrolling up) brings the tabs back. */
    var collapsed by mutableStateOf(false)
    val gone get() = hidden || overlays > 0
}

/** Keeps the floating bar out of sight for as long as the calling composable (a viewer, a full-screen dialog) is shown. */
@Composable fun HideDockWhileShown() {
    DisposableEffect(Unit) { Dock.overlays++; onDispose { Dock.overlays = (Dock.overlays - 1).coerceAtLeast(0) } }
}

/** Sits on the screen container and watches every list inside it: scrolling down collapses the bar, scrolling up expands it. */
class DockScroll : NestedScrollConnection {
    private var travel = 0f
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        val dy = consumed.y
        if (dy != 0f) {
            if (dy > 0f != travel > 0f) travel = 0f
            travel += dy
            if (travel < -40f) Dock.collapsed = true else if (travel > 24f) Dock.collapsed = false
        }
        return Offset.Zero
    }
}

/** Space a scrolling list needs at its end so the last row clears the floating bar. */
val LocalDockPad = compositionLocalOf { 0.dp }

/** Opens Settings. Null where the gear must not show (inside Settings itself). */
val LocalOpenSettings = staticCompositionLocalOf<(() -> Unit)?> { null }

/** Frosted-glass surface: translucent fill, soft highlight on the edge and a light shadow. */
@Composable fun Modifier.glass(shape: Shape = CircleShape): Modifier {
    val dark = MaterialTheme.colorScheme.background.luminance() < .5f
    val base = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = if (dark) .62f else .66f)
    val sheen = Brush.verticalGradient(
        if (dark) listOf(Color.White.copy(.16f), Color.White.copy(.05f)) else listOf(Color.White.copy(.85f), Color.White.copy(.35f))
    )
    val edge = Brush.linearGradient(
        if (dark) listOf(Color.White.copy(.55f), Color.White.copy(.06f), Color.White.copy(.28f))
        else listOf(Color.White, Color.White.copy(.25f), Color.White.copy(.9f))
    )
    return this
        .shadow(14.dp, shape, ambientColor = Color.Black.copy(.3f), spotColor = Color.Black.copy(.3f))
        .background(base, shape)
        .background(sheen, shape)
        .border(1.dp, edge, shape)
}

/** Round glass button, used for the settings gear and the back button over photos. */
@Composable fun GlassIconButton(icon: ImageVector, description: String, modifier: Modifier = Modifier, tint: Color = Color.Unspecified, onClick: () -> Unit) {
    Box(modifier.size(44.dp).glass(CircleShape).clip(CircleShape).clickable(onClick = onClick), Alignment.Center) {
        Icon(icon, description, Modifier.size(22.dp), tint = if (tint == Color.Unspecified) MaterialTheme.colorScheme.onSurface else tint)
    }
}

/** One action inside a glass bar: icon with a small label under it. */
@Composable fun GlassAction(icon: ImageVector, label: String, enabled: Boolean = true, tint: Color = Color.Unspecified, onClick: () -> Unit) {
    val color = if (tint == Color.Unspecified) MaterialTheme.colorScheme.onSurface else tint
    Column(Modifier.clip(CircleShape).alpha(if (enabled) 1f else .4f).clickable(enabled = enabled, onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, label, Modifier.size(24.dp), tint = color)
        Text(label, style = MaterialTheme.typography.labelSmall, color = color, maxLines = 1, overflow = TextOverflow.Clip)
    }
}

/** A glass pill that holds [content], centred, for the actions at the bottom of a viewer. */
@Composable fun GlassBar(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(modifier.glass(CircleShape).padding(horizontal = 8.dp, vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically, content = content)
}

private val dockTabs = listOf("Photos" to Icons.Rounded.PhotoLibrary, "Files" to Icons.Rounded.Folder, "Cloud" to Icons.Rounded.Cloud)

/** Floating bottom bar: a glass pill with the three main tabs and a second glass pill for search. Collapses to a round button + search while scrolling. */
@Composable fun GlassDock(tab: Int, onTab: (Int) -> Unit, onSearch: () -> Unit, modifier: Modifier = Modifier) {
    AnimatedVisibility(!Dock.gone, modifier, enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
        Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 16.dp, end = 16.dp, bottom = 12.dp).animateContentSize(), horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (Dock.collapsed) {
                val cur = dockTabs.getOrNull(tab)
                Box(Modifier.size(DOCK_HEIGHT).glass(CircleShape).clip(CircleShape).clickable { Dock.collapsed = false }, Alignment.Center) {
                    Icon(cur?.second ?: Icons.Rounded.KeyboardArrowUp, "Show tabs", Modifier.size(26.dp), tint = MaterialTheme.colorScheme.primary)
                }
                Spacer(Modifier.weight(1f))
            } else Row(Modifier.weight(1f).height(DOCK_HEIGHT).glass(CircleShape).padding(5.dp), verticalAlignment = Alignment.CenterVertically) {
                dockTabs.forEachIndexed { i, (label, icon) ->
                    val on = tab == i
                    val tint by animateColorAsState(if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, label = "dockTint")
                    val bg by animateColorAsState(if (on) MaterialTheme.colorScheme.primary.copy(alpha = .18f) else Color.Transparent, label = "dockBg")
                    Column(Modifier.weight(1f).fillMaxHeight().clip(CircleShape)
                        .background(bg)
                        .clickable { onTab(i) },
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        Icon(icon, label, Modifier.size(24.dp), tint = tint)
                        Text(label, style = MaterialTheme.typography.labelSmall, color = tint, maxLines = 1)
                    }
                }
            }
            Box(Modifier.size(DOCK_HEIGHT).glass(CircleShape).clip(CircleShape).clickable(onClick = onSearch), Alignment.Center) {
                Icon(Icons.Rounded.Search, "Search", Modifier.size(26.dp), tint = MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

val DOCK_HEIGHT = 64.dp
