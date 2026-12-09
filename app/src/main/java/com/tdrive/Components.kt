package com.tdrive

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Brand gradient used by hero cards. Dark enough for white text with every accent. */
@Composable fun heroBrush(): Brush {
    val ac = Look.accents[Look.accent].second
    return Brush.linearGradient(listOf(lerp(ac, Color.Black, .38f), lerp(Indigo, Color.Black, .35f)))
}

@Composable fun HeroCard(inset: Dp = 16.dp, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    CompositionLocalProvider(LocalContentColor provides Color.White) {
        Column(Modifier.padding(horizontal = inset, vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(heroBrush())
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(20.dp), content = content)
    }
}

/** White-on-gradient button for use inside a HeroCard. */
@Composable fun HeroButton(label: String, icon: ImageVector, onClick: () -> Unit) {
    Button(onClick, Modifier.fillMaxWidth().height(48.dp), colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color(0xFF111726))) {
        Icon(icon, null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)); Text(label)
    }
}

@Composable fun StorageRing(fraction: Float, modifier: Modifier = Modifier) {
    val f = if (fraction.isNaN()) 0f else fraction.coerceIn(0f, 1f)
    Box(modifier.size(84.dp), Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val w = 9.dp.toPx()
            val s = Size(size.width - w, size.height - w); val o = Offset(w / 2, w / 2)
            drawArc(Color.White.copy(alpha = .22f), 0f, 360f, false, o, s, style = Stroke(w))
            drawArc(Color.White, -90f, 360f * f, false, o, s, style = Stroke(w, cap = StrokeCap.Round))
        }
        Text("${(f * 100).toInt()}%", style = MaterialTheme.typography.titleMedium)
    }
}

@Composable fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 8.dp), color = MaterialTheme.colorScheme.onBackground, style = MaterialTheme.typography.titleMedium)
}

@Composable fun EmptyState(icon: ImageVector, title: String, body: String = "") {
    Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        IconBubble(icon, MaterialTheme.colorScheme.primary, 72.dp)
        Text(title, Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        if (body.isNotEmpty()) Text(body, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

@Composable fun IconBubble(icon: ImageVector, tint: Color, size: Dp = 44.dp) {
    Box(Modifier.size(size).clip(RoundedCornerShape(size * .32f)).background(tint.copy(alpha = .16f)), Alignment.Center) {
        Icon(icon, null, Modifier.size(size * .52f), tint)
    }
}

/** One row of any file list: a soft card with a highlighted selected state. */
@Composable fun VRow(
    headlineContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    supportingContent: (@Composable () -> Unit)? = null,
    leadingContent: (@Composable () -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null,
    selected: Boolean = false
) {
    val bg = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer
    ListItem(
        headlineContent = headlineContent,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 3.dp).clip(RoundedCornerShape(18.dp)).then(modifier),
        supportingContent = supportingContent,
        leadingContent = leadingContent,
        trailingContent = trailingContent,
        colors = ListItemDefaults.colors(containerColor = bg)
    )
}

@Composable fun VChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null
) {
    FilterChip(
        selected = selected, onClick = onClick, label = label, leadingIcon = leadingIcon, trailingIcon = trailingIcon, shape = CircleShape,
        colors = FilterChipDefaults.filterChipColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            selectedContainerColor = MaterialTheme.colorScheme.primary,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
            selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimary,
            selectedTrailingIconColor = MaterialTheme.colorScheme.onPrimary
        ),
        border = FilterChipDefaults.filterChipBorder(enabled = true, selected = selected, borderColor = MaterialTheme.colorScheme.outlineVariant)
    )
}

/** Titled settings group. */
@Composable fun SectionCard(title: String, icon: ImageVector, content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconBubble(icon, MaterialTheme.colorScheme.primary, 36.dp)
                Text(title, Modifier.padding(start = 12.dp), style = MaterialTheme.typography.titleMedium)
            }
            content()
        }
    }
}

@Composable fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f).padding(end = 12.dp)); Switch(checked, onChange)
    }
}

@Composable fun ToolTile(label: String, icon: ImageVector, tint: Color, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Column(modifier.clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceContainer).clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        IconBubble(icon, tint, 44.dp)
        Text(label, Modifier.padding(top = 8.dp).height(32.dp), style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** Tracks list scrolling: swipe up hides the chip rows, swipe down brings them back. */
class HideOnScroll : NestedScrollConnection {
    var visible by mutableStateOf(true)
        private set
    private var travel = 0f

    fun show() { travel = 0f; visible = true }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        // consumed = the list moved; positive leftover = pulling down while already at the top
        val dy = if (consumed.y != 0f) consumed.y else available.y.coerceAtLeast(0f)
        if (dy != 0f) {
            if (dy > 0f != travel > 0f) travel = 0f
            travel += dy
            if (travel < -48f) visible = false else if (travel > 24f) visible = true
        }
        return Offset.Zero
    }
}

/** The chips come back whenever one of [keys] (the current view or folder) changes. */
@Composable fun rememberHideOnScroll(vararg keys: Any?): HideOnScroll {
    val state = remember { HideOnScroll() }
    LaunchedEffect(*keys) { state.show() }
    return state
}

@Composable fun ColumnScope.CollapsingChips(visible: Boolean, content: @Composable ColumnScope.() -> Unit) {
    AnimatedVisibility(
        visible,
        enter = expandVertically(tween(220)) + fadeIn(tween(220)),
        exit = shrinkVertically(tween(180)) + fadeOut(tween(120))
    ) { Column(content = content) }
}
