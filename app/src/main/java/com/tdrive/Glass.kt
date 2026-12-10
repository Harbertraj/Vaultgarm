package com.tdrive

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.roundToInt

/** The floating bar never collapses or hides while scrolling. Only a screen's own bottom bar (selection actions, paste bar) or a full-screen viewer steps it aside. */
object Dock {
    var hidden by mutableStateOf(false)
    /** Full-screen viewers and dialogs (photo viewer, search, pickers) count themselves in here while they are open. */
    var overlays by mutableIntStateOf(0)
    val gone get() = hidden || overlays > 0
}

/** Keeps the floating bar out of sight for as long as the calling composable (a viewer, a full-screen dialog) is shown. */
@Composable fun HideDockWhileShown() {
    DisposableEffect(Unit) { Dock.overlays++; onDispose { Dock.overlays = (Dock.overlays - 1).coerceAtLeast(0) } }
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

private val dockTabs = listOf("Photos" to Icons.Outlined.PhotoLibrary, "Files" to Icons.Outlined.Folder, "Cloud" to Icons.Outlined.Cloud)

// ---- BitChord-style floating tab bar (measurements from BitChord's FloatingBottomBar) ----
/** Gap between the pill's edge and the tabs inside it. */
private val PILL_INSET = 4.dp
/** Gap between neighbouring tabs. */
private val TAB_GAP = 6.dp
/** Margin at either side of the screen. */
private val DOCK_GUTTER = 19.dp
/** Lift above the system navigation inset. */
private val DOCK_LIFT = 6.dp
/** A gesture bar's inset: the bar never sits lower than this, even with the gesture hint switched off. */
private val GESTURE_BAR_FLOOR = 15.dp
private val TAB_ICON_SIZE = 28.dp
private val TAB_ICON_LABEL_GAP = 1.dp
/** One spring drives the indicator and the glyph pop, so they arrive as one movement. */
private val GlassSpring = spring<Float>(dampingRatio = 0.72f, stiffness = 320f)
/** How far the indicator draws out along its travel (liquid feel), and how much of that is squashed out of its height. */
private const val STRETCH = 0.16f
private const val SQUASH = 0.5f

/** Bottom inset the floating bar stands on: system navigation inset, never less than a gesture bar's. */
@Composable fun dockBottomInset(): androidx.compose.ui.unit.Dp =
    maxOf(WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(), GESTURE_BAR_FLOOR) + DOCK_LIFT

@Suppress("DEPRECATION")
private fun realScreenHeight(c: android.content.Context): Int {
    val m = android.util.DisplayMetrics()
    (c.getSystemService(android.content.Context.WINDOW_SERVICE) as android.view.WindowManager).defaultDisplay.getRealMetrics(m)
    return m.heightPixels
}

/**
 * Some phones lay a full-screen dialog (a photo viewer) out lower than the visible screen, which cuts off the bar at its bottom.
 * Put this on the root of the dialog's content: [onGap] gets how far (in dp) the window reaches below the screen,
 * so the bar can add it to [dockBottomInset] and stand exactly where the floating dock stands.
 */
fun Modifier.trackWindowOverflow(onGap: (Dp) -> Unit): Modifier = composed {
    val view = LocalView.current; val density = LocalDensity.current
    onGloballyPositioned {
        val top = IntArray(2); view.getLocationOnScreen(top)
        val over = (top[1] + view.height - realScreenHeight(view.context)).coerceAtLeast(0)
        onGap(with(density) { over.toDp() })
    }
}

/**
 * Floating bottom bar, styled like BitChord's: one full-width glass pill with the tabs inside, a selection
 * pill that slides (and stretches) on a spring, tab icons 28dp with a 10sp label, drag across the bar to switch.
 * Search is its own round glass button of the same height. The bar always stays on screen while scrolling.
 */
@Composable fun GlassDock(tab: Int, onTab: (Int) -> Unit, onSearch: () -> Unit, modifier: Modifier = Modifier) {
    AnimatedVisibility(!Dock.gone, modifier, enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
        Row(Modifier.fillMaxWidth().padding(start = DOCK_GUTTER, end = DOCK_GUTTER, bottom = dockBottomInset()),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            DockTabs(tab, onTab, Modifier.weight(1f))
            val press = remember { MutableInteractionSource() }
            val pressed by press.collectIsPressedAsState()
            val scale by animateFloatAsState(if (pressed) .92f else 1f, GlassSpring, label = "searchPress")
            Box(Modifier.size(DOCK_HEIGHT).graphicsLayer { scaleX = scale; scaleY = scale }.glass(CircleShape).clip(CircleShape)
                .clickable(press, null, onClick = onSearch), Alignment.Center) {
                Icon(Icons.Outlined.Search, "Search", Modifier.size(TAB_ICON_SIZE), tint = MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

@Composable private fun DockTabs(tab: Int, onTab: (Int) -> Unit, modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val n = dockTabs.size
    var rowSize by remember { mutableStateOf(IntSize.Zero) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    val gapPx = with(density) { TAB_GAP.toPx() }
    val tabW = if (rowSize.width > 0) (rowSize.width - gapPx * (n - 1)) / n else 0f
    val step = if (rowSize.width > 0) (rowSize.width + gapPx) / n else 0f
    val target = if (step > 0f) tab * step + dragOffset else 0f
    val pillX by animateFloatAsState(target, GlassSpring, label = "dockPill")
    // how much of a tab's stride is still ahead of the indicator: widest mid-travel, exactly itself at rest
    val lag = if (step > 0f) (abs(target - pillX) / step).coerceIn(0f, 1f) else 0f
    val curTab by rememberUpdatedState(tab)
    val curStep by rememberUpdatedState(step)
    val curOnTab by rememberUpdatedState(onTab)
    var lastTick by remember { mutableIntStateOf(tab) }
    LaunchedEffect(tab) { dragOffset = 0f; lastTick = tab }

    Box(modifier.height(DOCK_HEIGHT).glass(CircleShape).padding(PILL_INSET)) {
        if (tabW > 0f) Box(Modifier.width(with(density) { tabW.toDp() }).fillMaxHeight()
            .graphicsLayer { translationX = pillX; scaleX = 1f + lag * STRETCH; scaleY = 1f - lag * STRETCH * SQUASH }
            .clip(CircleShape).background(MaterialTheme.colorScheme.primary.copy(alpha = .14f)))
        Row(Modifier.fillMaxSize().onSizeChanged { rowSize = it }.pointerInput(Unit) {
            var total = 0f; var from = curTab
            detectHorizontalDragGestures(
                onDragStart = { total = 0f; from = curTab },
                onDragCancel = { dragOffset = 0f },
                onDragEnd = {
                    if (curStep > 0f) {
                        val i = (from + total / curStep).coerceIn(0f, (n - 1).toFloat()).roundToInt()
                        if (i != curTab) curOnTab(i)
                    }
                    dragOffset = 0f
                },
                onHorizontalDrag = { _, d ->
                    if (curStep <= 0f) return@detectHorizontalDragGestures
                    total += d
                    val f = (from + total / curStep).coerceIn(0f, (n - 1).toFloat())
                    dragOffset = f * curStep - curTab * curStep
                    val near = f.roundToInt()
                    if (near != lastTick) { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); lastTick = near }
                }
            )
        }, horizontalArrangement = Arrangement.spacedBy(TAB_GAP), verticalAlignment = Alignment.CenterVertically) {
            dockTabs.forEachIndexed { i, (label, icon) ->
                val on = tab == i
                val tint by animateColorAsState(if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, label = "dockTint")
                val pop by animateFloatAsState(if (on) 1.08f else 1f, GlassSpring, label = "dockPop")
                Column(Modifier.weight(1f).fillMaxHeight().clip(CircleShape)
                    .clickable(remember { MutableInteractionSource() }, null) {
                        if (!on) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onTab(i)
                    },
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Icon(icon, label, Modifier.size(TAB_ICON_SIZE).graphicsLayer { scaleX = pop; scaleY = pop }, tint = tint)
                    Spacer(Modifier.height(TAB_ICON_LABEL_GAP))
                    Text(label, style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, letterSpacing = .5.sp, lineHeight = 12.sp),
                        color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

val DOCK_HEIGHT = 62.dp
