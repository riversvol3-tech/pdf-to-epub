package com.rivers.pdf2epub

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

fun accentColor(key: String): Color = when (key) {
    "mint" -> Color(0xFF21B58F)
    "amber" -> Color(0xFFE0A030)
    "rose" -> Color(0xFFE0577A)
    "violet" -> Color(0xFF8E6BE8)
    else -> Color(0xFF3AA0E8)
}

@Composable
fun AppTheme(dark: Boolean, accent: Color, amoled: Boolean = false, content: @Composable () -> Unit) {
    val scheme = when {
        dark && amoled -> darkColorScheme(
            primary = accent, onPrimary = Color(0xFF04131C), background = Color.Black,
            surface = Color(0xFF0A0A0C), surfaceVariant = Color(0xFF16161A), onSurfaceVariant = Color(0xFFA9ACB5),
            surfaceContainer = Color(0xFF0A0A0C),
        )
        dark -> darkColorScheme(
            primary = accent, onPrimary = Color(0xFF04131C), background = Color(0xFF111215),
            surface = Color(0xFF17181C), surfaceVariant = Color(0xFF23252B), onSurfaceVariant = Color(0xFFA9ACB5),
        )
        else -> lightColorScheme(
            primary = accent, onPrimary = Color.White, background = Color(0xFFF7F7F9),
            surface = Color.White, surfaceVariant = Color(0xFFE9EAEE), onSurfaceVariant = Color(0xFF5A5D66),
        )
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

@Composable
fun LabeledSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    display: (Float) -> String = { it.toInt().toString() },
    reset: Float? = null,
) {
    val accent = MaterialTheme.colorScheme.primary
    val track = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f)
    val thumbC = MaterialTheme.colorScheme.onSurface
    val lo = range.start
    val hi = range.endInclusive
    val home: Float? = reset
    val cur by rememberUpdatedState(value)
    val change by rememberUpdatedState(onChange)
    var dragging by remember { mutableStateOf(false) }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    fun valueAt(x: Float, w: Float, padPx: Float): Float {
        var t = ((x - padPx) / (w - 2 * padPx).coerceAtLeast(1f)).coerceIn(0f, 1f)
        if (rtl) t = 1f - t
        var v = lo + (hi - lo) * t
        if (home != null && kotlin.math.abs(v - home) < (hi - lo) * 0.015f) v = home
        return v
    }
    Column(modifier) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                display(value), fontSize = 13.sp,
                color = if (dragging || (home != null && value != home)) accent else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Canvas(
            Modifier.fillMaxWidth().height(30.dp)
                .pointerInput(lo, hi, home, rtl) {
                    val padPx = 10.dp.toPx()
                    detectTapGestures(
                        onDoubleTap = { if (home != null) change(home) },
                        onTap = { o -> change(valueAt(o.x, size.width.toFloat(), padPx)) },
                    )
                }
                .pointerInput(lo, hi, home, rtl) {
                    detectHorizontalDragGestures(
                        onDragStart = { dragging = true },
                        onDragEnd = { dragging = false },
                        onDragCancel = { dragging = false },
                    ) { ch, _ ->
                        ch.consume()
                        change(valueAt(ch.position.x, size.width.toFloat(), 10.dp.toPx()))
                    }
                },
        ) {
            val pad = 10.dp.toPx()
            val w = size.width - 2 * pad
            val y = size.height / 2f
            fun xOf(v: Float): Float {
                var f = ((v - lo) / (hi - lo).coerceAtLeast(0.0001f)).coerceIn(0f, 1f)
                if (rtl) f = 1f - f
                return pad + w * f
            }
            drawLine(track, Offset(pad, y), Offset(pad + w, y), 2.dp.toPx(), cap = StrokeCap.Round)
            val hx = xOf(home ?: lo)
            val vx = xOf(cur)
            drawLine(accent, Offset(minOf(hx, vx), y), Offset(maxOf(hx, vx), y), 3.dp.toPx(), cap = StrokeCap.Round)
            drawCircle(if (dragging) accent else thumbC, (if (dragging) 9.dp else 7.dp).toPx(), Offset(vx, y))
        }
    }
}

@Composable
fun Pill(text: String, selected: Boolean, onClick: () -> Unit) {
    val accent = MaterialTheme.colorScheme.primary
    Box(
        Modifier.clip(RoundedCornerShape(8.dp))
            .background(if (selected) accent.copy(alpha = 0.16f) else Color.Transparent)
            .border(
                1.dp,
                if (selected) accent.copy(alpha = 0.7f) else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f),
                RoundedCornerShape(8.dp),
            )
            .clickable { onClick() }
            .padding(horizontal = 13.dp, vertical = 7.dp),
    ) { Text(text, color = if (selected) accent else MaterialTheme.colorScheme.onSurface, fontSize = 13.sp, maxLines = 1) }
}

@Composable
fun SwitchRow(title: String, desc: String?, checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, fontSize = 15.sp)
            if (desc != null) Text(desc, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

class TabItem(val key: String, val label: String, val icon: ImageVector? = null)

private const val TAB_IDS = "tab_strip_ids"

fun orderedTabs(id: String, tabs: List<TabItem>): List<TabItem> {
    val saved = Prefs.list("tabs_$id")
    if (saved.isEmpty()) return tabs
    val byKey = tabs.associateBy { it.key }
    return saved.mapNotNull { byKey[it] } + tabs.filter { it.key !in saved }
}

fun resetAllTabOrders() {
    Prefs.list(TAB_IDS).forEach { Prefs.setList("tabs_$it", emptyList()) }
}

@Composable
fun TabStrip(id: String, tabs: List<TabItem>, selected: String, onSelect: (String) -> Unit, modifier: Modifier = Modifier) {
    var version by remember { mutableStateOf(0) }
    var reorder by remember { mutableStateOf(false) }
    val select by rememberUpdatedState(onSelect)
    val shown = remember(tabs.map { it.key + it.label }, version, Prefs.list("tabs_$id")) { orderedTabs(id, tabs) }
    val accent = MaterialTheme.colorScheme.primary
    Row(modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
        shown.forEach { t ->
            val on = t.key == selected
            Column(
                Modifier.clip(RoundedCornerShape(8.dp))
                    .pointerInput(t.key) { detectTapGestures(onTap = { select(t.key) }, onLongPress = { reorder = true }) }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (t.icon != null) Icon(t.icon, null, Modifier.size(22.dp), tint = if (on) accent else MaterialTheme.colorScheme.onSurfaceVariant)
                Text(t.label, fontSize = 12.sp, color = if (on) accent else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, softWrap = false)
                Box(Modifier.padding(top = 3.dp).width(22.dp).height(2.dp).background(if (on) accent else Color.Transparent, RoundedCornerShape(1.dp)))
            }
        }
        if (shown.size > 2) Text(
            "⇄",
            Modifier.padding(horizontal = 8.dp).clip(CircleShape).clickable { reorder = true }.padding(6.dp),
            fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
        )
    }
    if (reorder) ReorderTabsDialog(id, tabs) { reorder = false; version++ }
}

@Composable
fun ReorderTabsDialog(id: String, tabs: List<TabItem>, onDone: () -> Unit) {
    var order by remember { mutableStateOf(orderedTabs(id, tabs).map { it.key }) }
    val byKey = tabs.associateBy { it.key }
    fun save(l: List<String>) {
        order = l
        Prefs.setList("tabs_$id", l)
        val ids = Prefs.list(TAB_IDS)
        if (id !in ids) Prefs.setList(TAB_IDS, ids + id)
    }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text("Order of the tabs") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                order.forEachIndexed { i, k ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        val t = byKey[k]
                        if (t?.icon != null) Icon(t.icon, null, Modifier.size(20.dp))
                        Text(t?.label ?: k, Modifier.weight(1f).padding(start = 6.dp))
                        Icon(
                            Icons.Filled.KeyboardArrowUp, "Move up",
                            tint = if (i > 0) MaterialTheme.colorScheme.primary else Color.Transparent,
                            modifier = Modifier.clip(CircleShape).clickable(enabled = i > 0) {
                                save(order.toMutableList().also { java.util.Collections.swap(it, i, i - 1) })
                            }.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                        Icon(
                            Icons.Filled.KeyboardArrowDown, "Move down",
                            tint = if (i < order.size - 1) MaterialTheme.colorScheme.primary else Color.Transparent,
                            modifier = Modifier.clip(CircleShape).clickable(enabled = i < order.size - 1) {
                                save(order.toMutableList().also { java.util.Collections.swap(it, i, i + 1) })
                            }.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDone) { Text("Done") } },
        dismissButton = {
            TextButton(onClick = { Prefs.setList("tabs_$id", emptyList()); order = tabs.map { it.key } }) { Text("Reset to default") }
        },
    )
}

/** Controls on top (height-capped, scroll only inside), tab strip pinned underneath. */
@Composable
fun TabbedPanel(
    id: String, tabs: List<TabItem>, selected: String, onSelect: (String) -> Unit,
    modifier: Modifier = Modifier, maxHeight: Dp = 210.dp, content: @Composable () -> Unit,
) {
    Column(modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = maxHeight).verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) { content() }
        TabStrip(id, tabs, selected, onSelect, Modifier.padding(horizontal = 4.dp))
    }
}
