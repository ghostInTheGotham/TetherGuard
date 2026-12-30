package dev.smarthotspot.lab

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * The inventory still owns QR and removal lifetimes. The tab bar asks the
 * existing predicate at the actual click, not a cached readiness label.
 * A missing predicate fails closed. This is UI navigation only.
 */
internal class InventoryNavigationGate {
    private var check: (() -> Boolean)? = null
    var enabled by mutableStateOf(false)
        private set

    fun attach(predicate: () -> Boolean) {
        check = predicate
        refresh()
    }

    fun refresh() {
        enabled = allowNow()
    }

    fun allowNow(): Boolean = check?.invoke() == true

    fun detach() {
        check = null
        enabled = false
    }
}

@Composable
internal fun OverviewNavigation(
    page: String,
    canSwitch: Boolean,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val tabs = listOf("dashboard" to "Overview", "devices" to "Devices", "setup" to "Settings")
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface
    ) {
        Column {
            androidx.compose.material3.HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                Modifier.fillMaxWidth().selectableGroup().padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                tabs.forEach { (destination, label) ->
                    val selected = page == destination
                    val enabled = selected || canSwitch
                    val ink = when {
                        selected -> MaterialTheme.colorScheme.onSurface
                        enabled -> MaterialTheme.colorScheme.onSurfaceVariant
                        else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.50f)
                    }
                    Column(
                        modifier = Modifier.weight(1f)
                            .heightIn(min = 62.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (selected) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent)
                            .selectable(
                                selected = selected,
                                enabled = enabled,
                                role = Role.Tab,
                                onClick = { if (!selected && canSwitch) onSelect(destination) }
                            )
                            .padding(horizontal = 4.dp, vertical = 7.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)
                    ) {
                        TabSymbol(destination, ink)
                        Text(
                            label,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = ink
                        )
                    }
                }
            }
        }
    }
}

// Small original line icons; no external icon library or asset dependency.
// Their labels supply accessibility semantics, so the canvas is decorative.
@Composable
private fun TabSymbol(destination: String, ink: Color) {
    Canvas(Modifier.size(22.dp)) {
        val w = size.width
        val h = size.height
        val stroke = 1.7.dp.toPx()
        fun pt(x: Float, y: Float) = Offset(w * x, h * y)
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) =
            drawLine(ink, pt(x1,y1), pt(x2,y2), stroke, StrokeCap.Round)
        when (destination) {
            "dashboard" -> {
                val home = Path().apply {
                    moveTo(w * 0.09f, h * 0.44f)
                    lineTo(w * 0.5f, h * 0.12f)
                    lineTo(w * 0.91f, h * 0.44f)
                    lineTo(w * 0.91f, h * 0.88f)
                    lineTo(w * 0.62f, h * 0.88f)
                    lineTo(w * 0.62f, h * 0.61f)
                    lineTo(w * 0.38f, h * 0.61f)
                    lineTo(w * 0.38f, h * 0.88f)
                    lineTo(w * 0.09f, h * 0.88f)
                    close()
                }
                drawPath(home, ink, style = Stroke(stroke))
            }
            "devices" -> {
                drawRoundRect(ink, pt(0.18f,0.16f), Size(w*0.64f,h*0.54f),
                    CornerRadius(stroke), style = Stroke(stroke))
                line(0.08f,0.83f,0.92f,0.83f)
                line(0.18f,0.70f,0.08f,0.83f)
                line(0.82f,0.70f,0.92f,0.83f)
            }
            else -> {
                listOf(0.25f,0.50f,0.75f).forEachIndexed { index, y ->
                    val x = if (index == 1) 0.36f else 0.65f
                    line(0.10f,y,x-0.11f,y)
                    line(x+0.11f,y,0.90f,y)
                    drawCircle(ink, w*0.09f, pt(x,y), style = Stroke(stroke))
                }
            }
        }
    }
}
