package att.android.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge

/** One item in a screen's ⋮ menu. */
data class MenuAction(val label: String, val onClick: () -> Unit)

/**
 * Standard screen: title bar with optional back arrow and ⋮ menu, then a scrolling column.
 * [bottom] holds the screen's main action, pinned above the system bar.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppScreen(
    title: String,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    menu: List<MenuAction> = emptyList(),
    bottom: (@Composable () -> Unit)? = null,
    content: LazyListScope.() -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1)
                        if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                },
                navigationIcon = {
                    if (onBack != null) IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (menu.isNotEmpty()) {
                        Box {
                            IconButton(onClick = { open = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "More") }
                            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                                for (m in menu) DropdownMenuItem(text = { Text(m.label) }, onClick = { open = false; m.onClick() })
                            }
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        bottomBar = {
            if (bottom != null) {
                Surface(color = MaterialTheme.colorScheme.background) {
                    // Keep the main action above the phone's own back/home buttons or gesture bar.
                    Column(Modifier.fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.navigationBars)
                        .padding(horizontal = 20.dp, vertical = 12.dp)) {
                        HorizontalDivider(color = LocalMarks.current.rule, modifier = Modifier.padding(bottom = 12.dp))
                        bottom()
                    }
                }
            }
        },
    ) { inner ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 20.dp, end = 20.dp,
                top = inner.calculateTopPadding() + 4.dp,
                bottom = inner.calculateBottomPadding() + 24.dp,
            ),
            content = content,
        )
    }
}

/** Section heading inside a screen. */
@Composable
fun SectionTitle(text: String, trailing: String? = null) {
    Row(Modifier.fillMaxWidth().padding(top = 24.dp, bottom = 6.dp), verticalAlignment = Alignment.Bottom) {
        Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        if (trailing != null) Text(trailing, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f), thickness = 1.5.dp)
}

/** The mark in a register's margin. */
enum class Mark { PRESENT, LATE, ABSENT, EXCUSED, GRANTED, WAITING, NONE, OK, WARN }

@Composable
fun MarkBadge(mark: Mark, size: Int = 30) {
    val c = LocalMarks.current
    val (letter, color, filled) = when (mark) {
        Mark.PRESENT -> Triple("✓", c.present, true)
        Mark.LATE -> Triple("L", c.late, true)
        Mark.ABSENT -> Triple("A", c.absent, true)
        Mark.EXCUSED -> Triple("E", c.excused, true)
        Mark.GRANTED -> Triple("G", c.present, false)
        Mark.WAITING -> Triple("…", c.late, false)
        Mark.OK -> Triple("✓", c.present, false)
        Mark.WARN -> Triple("!", c.late, false)
        Mark.NONE -> Triple("", c.rule, false)
    }
    Box(
        Modifier.size(size.dp).then(
            if (filled) Modifier.background(color, CircleShape)
            else Modifier.border(1.5.dp, if (mark == Mark.NONE) MaterialTheme.colorScheme.outline else color, CircleShape)
        ),
        contentAlignment = Alignment.Center,
    ) {
        Text(letter, style = MaterialTheme.typography.labelLarge,
            color = if (filled) MaterialTheme.colorScheme.background else color)
    }
}

/**
 * A ruled register line: mark in the margin, name and detail, optional trailing text.
 * Tapping it runs [onClick] if given.
 */
@Composable
fun RegisterRow(
    title: String,
    detail: String? = null,
    mark: Mark? = null,
    trailing: String? = null,
    onClick: (() -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 56.dp)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (mark != null) {
            MarkBadge(mark)
            Spacer(Modifier.width(14.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
            if (!detail.isNullOrBlank()) Text(detail, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (trailing != null) Text(trailing, style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp))
    }
    HorizontalDivider(color = LocalMarks.current.rule)
}

/** Plain paragraph of guidance. */
@Composable
fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(vertical = 8.dp))
}

enum class Tone { INFO, WARNING, ERROR, SUCCESS }

/** A short message that needs attention: something is off, or something just happened. */
@Composable
fun Notice(text: String, tone: Tone = Tone.INFO) {
    val c = LocalMarks.current
    val accent = when (tone) {
        Tone.INFO -> MaterialTheme.colorScheme.primary
        Tone.WARNING -> c.late
        Tone.ERROR -> c.absent
        Tone.SUCCESS -> c.present
    }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp)
            .background(accent.copy(alpha = 0.10f), RoundedCornerShape(6.dp))
            .padding(end = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(4.dp).heightIn(min = 44.dp).background(accent, RoundedCornerShape(topStart = 6.dp, bottomStart = 6.dp)))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(start = 12.dp, top = 10.dp, bottom = 10.dp))
    }
}

/** The screen's main action. */
@Composable
fun MainAction(label: String, icon: ImageVector? = null, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().height(54.dp), shape = RoundedCornerShape(10.dp)) {
        if (icon != null) { Icon(icon, null); Spacer(Modifier.width(10.dp)) }
        Text(label, style = MaterialTheme.typography.labelLarge)
    }
}

/** A secondary action, full width. */
@Composable
fun SideAction(label: String, icon: ImageVector? = null, enabled: Boolean = true, onClick: () -> Unit) {
    FilledTonalButton(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().padding(top = 8.dp).height(50.dp),
        shape = RoundedCornerShape(10.dp)) {
        if (icon != null) { Icon(icon, null); Spacer(Modifier.width(10.dp)) }
        Text(label, style = MaterialTheme.typography.labelLarge)
    }
}

/** Two equal secondary actions side by side. */
@Composable
fun ActionPair(a: String, onA: () -> Unit, b: String, onB: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedButton(onClick = onA, modifier = Modifier.weight(1f).height(48.dp), shape = RoundedCornerShape(10.dp)) { Text(a) }
        OutlinedButton(onClick = onB, modifier = Modifier.weight(1f).height(48.dp), shape = RoundedCornerShape(10.dp)) { Text(b) }
    }
}

/**
 * The one number that matters on a screen (for example "34 of 42 present"), with a ruled
 * progress line made of the attendance colours.
 */
@Composable
fun Tally(count: Int, of: Int, label: String, late: Int = 0, detail: String? = null) {
    val c = LocalMarks.current
    Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp)) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text("$count", style = MaterialTheme.typography.displayMedium, color = MaterialTheme.colorScheme.onBackground)
            Text(" of $of $label", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp, bottom = 6.dp))
        }
        val total = maxOf(of, 1).toFloat()
        Row(Modifier.fillMaxWidth().padding(top = 8.dp).height(8.dp).background(c.rule, RoundedCornerShape(4.dp))) {
            val onTime = (count - late).coerceAtLeast(0) / total
            if (onTime > 0f) Box(Modifier.weight(onTime).fillMaxSize().background(c.present, RoundedCornerShape(4.dp)))
            if (late > 0) Box(Modifier.weight(late / total).fillMaxSize().background(c.late))
            val rest = 1f - count / total
            if (rest > 0f) Spacer(Modifier.weight(rest))
        }
        if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp))
    }
}

/** True in screenshot tests: show the end state of animations instead of their first frame. */
val LocalStill = androidx.compose.runtime.staticCompositionLocalOf { false }

/** States of the student's check-in ring. */
enum class RingState { WAITING, WORKING, DONE, FAILED }

/**
 * The check-in ring: a slow breathing ring while looking or listening, which fills with ink and
 * draws a tick when the teacher's phone confirms. The only ambient motion in the apps.
 */
@Composable
fun CheckRing(state: RingState, label: String, modifier: Modifier = Modifier) {
    val c = LocalMarks.current
    val ink = MaterialTheme.colorScheme.primary
    val ctx = LocalContext.current
    val reduceMotion = remember {
        // Animations turned off in system settings: keep the ring still.
        try {
            android.provider.Settings.Global.getFloat(ctx.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        } catch (e: Exception) {
            false
        }
    }
    val breathe = rememberInfiniteTransition(label = "breathe")
    val pulse by breathe.animateFloat(
        initialValue = 0f, targetValue = 1f, label = "pulse",
        animationSpec = infiniteRepeatable(tween(1600, easing = LinearEasing), RepeatMode.Reverse),
    )
    // Previews and screenshot tests show the finished state, since they render one frame.
    val still = androidx.compose.ui.platform.LocalInspectionMode.current || LocalStill.current
    val fill = remember { Animatable(if (still && state == RingState.DONE) 1f else 0f) }
    val tick = remember { Animatable(if (still && state == RingState.DONE) 1f else 0f) }
    LaunchedEffect(state) {
        if (still) return@LaunchedEffect
        if (state == RingState.DONE) {
            fill.animateTo(1f, tween(450))
            tick.animateTo(1f, tween(350))
        } else {
            fill.snapTo(0f); tick.snapTo(0f)
        }
    }
    val doneColor = c.present
    val ringColor = when (state) {
        RingState.FAILED -> c.absent
        RingState.DONE -> doneColor
        else -> ink
    }
    Column(modifier.fillMaxWidth().padding(vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Canvas(Modifier.size(180.dp)) {
            val r = size.minDimension / 2
            val moving = state == RingState.WAITING || state == RingState.WORKING
            val grow = if (moving && !reduceMotion) pulse else 0f
            // Soft halo outside the ring that breathes while looking or listening.
            if (moving) drawCircle(ringColor.copy(alpha = 0.10f + 0.10f * grow), radius = r * (0.86f + 0.06f * grow),
                style = Stroke(width = r * (0.10f + 0.10f * grow)))
            // Ring.
            drawCircle(ringColor, radius = r * 0.78f, style = Stroke(width = 6.dp.toPx()))
            // Ink fill.
            if (fill.value > 0f) drawCircle(doneColor, radius = r * 0.78f * fill.value)
            // Cross when not confirmed, so the state does not rely on colour alone.
            if (state == RingState.FAILED) {
                val d = r * 0.26f
                val w = 8.dp.toPx()
                drawLine(ringColor, Offset(center.x - d, center.y - d), Offset(center.x + d, center.y + d), w, StrokeCap.Round)
                drawLine(ringColor, Offset(center.x + d, center.y - d), Offset(center.x - d, center.y + d), w, StrokeCap.Round)
            }
            // Tick, drawn in two strokes.
            if (tick.value > 0f) {
                val a = Offset(center.x - r * 0.30f, center.y + r * 0.02f)
                val b = Offset(center.x - r * 0.08f, center.y + r * 0.24f)
                val e = Offset(center.x + r * 0.34f, center.y - r * 0.22f)
                val t = tick.value
                val w = 10.dp.toPx()
                val first = minOf(t / 0.4f, 1f)
                drawLine(Color.White, a, Offset(a.x + (b.x - a.x) * first, a.y + (b.y - a.y) * first), w, StrokeCap.Round)
                if (t > 0.4f) {
                    val second = (t - 0.4f) / 0.6f
                    drawLine(Color.White, b, Offset(b.x + (e.x - b.x) * second, b.y + (e.y - b.y) * second), w, StrokeCap.Round)
                }
            }
        }
        Text(label, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 16.dp))
    }
}

/** Thin progress line for work in progress (connecting, sending). */
@Composable
fun Working() {
    LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp), color = MaterialTheme.colorScheme.primary,
        trackColor = LocalMarks.current.rule)
}

/** Edge-to-edge Compose content in the app theme. */
fun androidx.activity.ComponentActivity.setAppContent(content: @Composable () -> Unit) {
    enableEdgeToEdge()
    setContent { AppTheme { content() } }
}
