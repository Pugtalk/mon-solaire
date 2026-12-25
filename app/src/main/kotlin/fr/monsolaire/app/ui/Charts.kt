package fr.monsolaire.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.monsolaire.core.CurvePoint
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** Camembert à deux parts, [share] en couleur [color] et le reste en [rest]. */
@Composable
fun Donut(share: Double?, color: Color, rest: Color, description: String, modifier: Modifier = Modifier) {
    Box(modifier.semantics { contentDescription = description }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(116.dp)) {
            val w = 15.dp.toPx()
            val box = Size(size.width - w, size.height - w)
            fun arc(c: Color, start: Float, sweep: Float) =
                drawArc(c, start, sweep, false, Offset(w / 2, w / 2), box, style = Stroke(w))
            if (share == null) { arc(Palette.raised, 0f, 360f); return@Canvas }
            val a = (share * 360).toFloat()
            // Un petit vide sépare les deux parts quand elles existent toutes les deux.
            val gap = if (a > 4 && a < 356) 3f else 0f
            if (a > gap) arc(color, -90f + gap / 2, a - gap)
            if (360 - a > gap) arc(rest, -90f + a + gap / 2, 360 - a - gap)
        }
        Value(percent(share), 26.sp)
    }
}

@Composable
fun LegendDot(color: Color, text: String) = Row(
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
) {
    Box(Modifier.size(10.dp).background(color, CircleShape))
    Text(text, color = Palette.muted, fontSize = 13.sp)
}

/** Mini courbe d'une carte, sur la journée entière. */
@Composable
fun Sparkline(points: List<Pair<Int, Double>>, color: Color, modifier: Modifier = Modifier) = Canvas(modifier.fillMaxWidth().height(44.dp)) {
    drawLine(Palette.line, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
    val top = points.maxOfOrNull { it.second }?.takeIf { it > 0 } ?: return@Canvas
    fun at(p: Pair<Int, Double>) = Offset(p.first / 1440f * size.width, (size.height - 3.dp.toPx()) * (1 - (p.second / top).toFloat()) + 3.dp.toPx())
    val path = Path()
    points.forEachIndexed { i, p ->
        val o = at(p)
        if (i == 0 || p.first - points[i - 1].first > 5) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y)
    }
    drawPath(path, color, style = Stroke(2.dp.toPx(), join = StrokeJoin.Round, cap = StrokeCap.Round))
    drawCircle(Palette.ink, 3.dp.toPx(), at(points.last()))
}

/** Échelle ronde couvrant [low]..[high] avec environ quatre graduations. */
internal fun ticks(low: Double, high: Double): List<Double> {
    val span = max(high, 1.0) - min(low, 0.0)
    val unit = 10.0.pow(floor(log10(span / 4)))
    val step = listOf(1.0, 2.0, 5.0, 10.0).map { it * unit }.first { it >= span / 4 }
    return (floor(min(low, 0.0) / step).toInt()..ceil(max(high, step) / step).toInt()).map { it * step }
}

private val axisStyle = TextStyle(color = Palette.muted, fontSize = 11.sp)

private class Plot(val left: Float, val width: Float, val height: Float, val low: Double, val high: Double) {
    fun y(v: Double) = (height * (high - v) / (high - low)).toFloat()
}

private fun DrawScope.axes(text: TextMeasurer, scale: List<Double>, unit: (Double) -> String): Plot {
    val labels = scale.map { text.measure(unit(it), axisStyle) }
    val left = labels.maxOf { it.size.width } + 8.dp.toPx()
    val height = size.height - 22.dp.toPx()
    val plot = Plot(left, size.width - left, height, scale.first(), scale.last())
    scale.forEachIndexed { i, v ->
        val y = plot.y(v)
        drawLine(if (v == 0.0) Palette.muted else Palette.line, Offset(left, y), Offset(size.width, y), 1.dp.toPx())
        val h = labels[i].size.height
        drawText(labels[i], topLeft = Offset(left - 8.dp.toPx() - labels[i].size.width, (y - h / 2).coerceIn(0f, height - h / 2)))
    }
    return plot
}

private fun DrawScope.xLabel(text: TextMeasurer, label: String, center: Float) {
    val t = text.measure(label, axisStyle)
    drawText(t, topLeft = Offset((center - t.size.width / 2).coerceIn(0f, size.width - t.size.width), size.height - t.size.height))
}

/** Suit le doigt posé ou glissé horizontalement et renvoie sa position, de 0 à 1. */
private fun Modifier.scrub(onMove: (Float) -> Unit) = pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown()
        onMove(down.position.x / size.width)
        horizontalDrag(down.id) { onMove(it.position.x / size.width); it.consume() }
    }
}

data class CurveSeries(val color: Color, val value: (CurvePoint) -> Double?)

/** Courbes de puissance sur 24 h ; le réseau passe sous zéro quand on injecte. */
@Composable
fun DayCurve(points: List<CurvePoint>, series: List<CurveSeries>, selected: Int?, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val text = rememberTextMeasurer()
    val values = points.flatMap { p -> series.mapNotNull { it.value(p) } }
    val scale = ticks(values.minOrNull() ?: 0.0, values.maxOrNull() ?: 1000.0)
    var left by remember { mutableStateOf(0f) }
    Canvas(
        modifier.fillMaxWidth().height(230.dp)
            .semantics { contentDescription = "Courbe de puissance de la journée. Toucher pour lire les valeurs." }
            .scrub { x -> onSelect((((x - left) / (1 - left)).coerceIn(0f, 1f) * 1435).roundToInt() / 5 * 5) },
    ) {
        val plot = axes(text, scale) { if (it == 0.0) "0" else trim(it / 1000) + " kW" }
        left = plot.left / size.width
        fun x(minute: Int) = plot.left + plot.width * minute / 1440f
        for (h in 0..24 step 6) xLabel(text, "${h}h", x(h * 60))
        series.forEach { s ->
            val path = Path()
            var previous: Int? = null
            points.forEach { p ->
                val v = s.value(p)
                if (v == null) { previous = null; return@forEach }
                if (previous == null || p.minuteOfDay - previous!! > 5) path.moveTo(x(p.minuteOfDay), plot.y(v)) else path.lineTo(x(p.minuteOfDay), plot.y(v))
                previous = p.minuteOfDay
            }
            drawPath(path, s.color, style = Stroke(2.dp.toPx(), join = StrokeJoin.Round, cap = StrokeCap.Round))
        }
        if (selected != null) {
            drawLine(Palette.ink, Offset(x(selected), 0f), Offset(x(selected), plot.height), 1.dp.toPx())
            points.firstOrNull { it.minuteOfDay == selected }?.let { p ->
                series.forEach { s ->
                    s.value(p)?.let {
                        drawCircle(Palette.card, 6.dp.toPx(), Offset(x(selected), plot.y(it)))
                        drawCircle(s.color, 4.dp.toPx(), Offset(x(selected), plot.y(it)))
                    }
                }
            }
        }
    }
}

data class EnergyBar(val label: String, val title: String, val selfUsedWh: Double, val importWh: Double, val exportWh: Double)

/** Au-dessus de zéro ce que la maison consomme, en dessous ce qui part au réseau. */
@Composable
fun EnergyBars(bars: List<EnergyBar>, selected: Int?, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val text = rememberTextMeasurer()
    val scale = ticks(-bars.maxOf { it.exportWh }, bars.maxOf { it.selfUsedWh + it.importWh })
    var left by remember { mutableStateOf(0f) }
    val count = bars.size
    Canvas(
        modifier.fillMaxWidth().height(210.dp)
            .semantics { contentDescription = "Énergie par période. Toucher une barre pour lire les valeurs." }
            .pointerInput(count) {
                awaitEachGesture {
                    fun pick(x: Float) = onSelect((((x / size.width - left) / (1 - left)) * count).toInt().coerceIn(0, count - 1))
                    val down = awaitFirstDown()
                    pick(down.position.x)
                    horizontalDrag(down.id) { pick(it.position.x); it.consume() }
                }
            },
    ) {
        val plot = axes(text, scale) { if (it == 0.0) "0" else trim(it / 1000) + " kWh" }
        left = plot.left / size.width
        val slot = plot.width / bars.size
        val width = min(slot * 0.68f, 24.dp.toPx())
        val gap = 2.dp.toPx()
        val every = ceil(bars.size / 8f).toInt()
        bars.forEachIndexed { i, b ->
            val cx = plot.left + slot * (i + 0.5f)
            val alpha = if (selected == null || selected == i) 1f else 0.45f
            fun bar(from: Double, to: Double, c: Color, roundTop: Boolean, roundBottom: Boolean, shift: Float) {
                val y1 = plot.y(max(from, to))
                val y2 = plot.y(min(from, to)) - shift
                if (y2 - y1 < 0.5f) return
                val r = CornerRadius(min(4.dp.toPx(), min(width / 2, y2 - y1)))
                val z = CornerRadius.Zero
                drawPath(Path().apply {
                    addRoundRect(RoundRect(Rect(cx - width / 2, y1, cx + width / 2, y2),
                        if (roundTop) r else z, if (roundTop) r else z, if (roundBottom) r else z, if (roundBottom) r else z))
                }, c, alpha)
            }
            bar(0.0, b.selfUsedWh, Palette.solar, b.importWh <= 0, false, 0f)
            bar(b.selfUsedWh, b.selfUsedWh + b.importWh, Palette.grid, true, false, if (b.selfUsedWh > 0) gap else 0f)
            bar(0.0, -b.exportWh, Palette.home, false, true, 0f)
            if (i % every == 0) xLabel(text, b.label, cx)
        }
    }
}

private fun trim(v: Double): String {
    val s = if (abs(v) >= 10 || v == floor(v)) "${v.roundToInt()}" else "%.2f".format(java.util.Locale.FRANCE, v).trimEnd('0')
    return s.replace("-", "−")
}
