package fr.monsolaire.app.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.monsolaire.core.LiveBalance

/** Maison avec les flux du moment. Le dessin utilise un repère fixe de 360 × 220. */
@Composable
fun HouseView(b: LiveBalance, modifier: Modifier = Modifier) {
    val phase by rememberInfiniteTransition(label = "flux").animateFloat(
        0f, 16f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "phase",
    )
    val gridLabel = if ((b.gridW ?: 0.0) < 0) "Vers le réseau" else "Depuis le réseau"
    val gridValue = watts(b.exportW?.takeIf { it > 0 } ?: b.importW)
    val summary = "$gridLabel ${gridValue.flat()}, solaire ${watts(b.solarW).flat()}, consommation ${watts(b.homeW).flat()}"
    Column(modifier.clearAndSetSemantics { contentDescription = summary }) {
        Row(Modifier.fillMaxWidth()) {
            Label(gridLabel, gridValue, Modifier.weight(1f))
            Label("Solaire", watts(b.solarW), Modifier.weight(1f))
            Label("Consommation", watts(b.homeW), Modifier.weight(1f))
        }
        Canvas(Modifier.fillMaxWidth().height(230.dp)) {
            val k = minOf(size.width / 360f, size.height / 220f)
            withTransform({
                translate((size.width - 360 * k) / 2, (size.height - 220 * k) / 2)
                scale(k, k, Offset.Zero)
            }) { drawHouse(b, phase) }
        }
    }
}

@Composable
private fun Label(name: String, value: Pair<String, String>, modifier: Modifier) =
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(name, color = Palette.muted, fontSize = 13.sp, maxLines = 1)
        Value(value, 24.sp)
    }

private fun poly(vararg p: Float) = Path().apply {
    moveTo(p[0], p[1])
    for (i in 2 until p.size step 2) lineTo(p[i], p[i + 1])
}

private fun DrawScope.drawHouse(b: LiveBalance, phase: Float) {
    fun shape(color: Color, vararg p: Float) = drawPath(poly(*p).apply { close() }, color)

    shape(Color(0xFF1A2130), 0f, 184f, 180f, 160f, 360f, 184f, 180f, 214f)
    // Façade, pignon, toit
    shape(Color(0xFFDDE3EE), 96f, 98f, 206f, 112f, 206f, 192f, 96f, 178f)
    shape(Color(0xFFB4BDCE), 206f, 112f, 250f, 58f, 294f, 100f, 294f, 178f, 206f, 192f)
    shape(Color(0xFF7D879A), 88f, 100f, 134f, 42f, 252f, 54f, 206f, 116f)
    // Panneaux
    shape(Color(0xFF24324D), 106f, 94f, 140f, 50f, 236f, 60f, 202f, 105f)
    val cell = Color(0xFF7F93B8)
    for (i in 1..3) {
        val t = i / 4f
        drawLine(cell, Offset(106 + 96 * t, 94 + 11 * t), Offset(140 + 96 * t, 50 + 10 * t), 0.8f)
    }
    drawLine(cell, Offset(123f, 72f), Offset(219f, 82.5f), 0.8f)
    // Fenêtre et porte éclairées
    shape(Color(0xFFFFE9B0), 164f, 132f, 190f, 135f, 190f, 160f, 164f, 157f)
    shape(Color(0xFF8792A6), 236f, 138f, 262f, 134f, 262f, 183f, 236f, 187f)
    // Pylône
    val pole = Color(0xFF9AA5B8)
    drawLine(pole, Offset(34f, 60f), Offset(34f, 184f), 4f, StrokeCap.Round)
    drawLine(pole, Offset(16f, 76f), Offset(52f, 76f), 3f, StrokeCap.Round)
    drawLine(pole, Offset(20f, 92f), Offset(48f, 92f), 3f, StrokeCap.Round)
    // Tableau électrique
    drawRoundRect(Color(0xFF4A556B), Offset(122f, 132f), Size(16f, 22f), androidx.compose.ui.geometry.CornerRadius(3f))

    flow(poly(130f, 98f, 130f, 130f), Palette.solar, b.solarW, phase, forward = true)
    flow(poly(34f, 92f, 70f, 142f, 120f, 142f), Palette.grid, b.gridW, phase, forward = (b.gridW ?: 0.0) >= 0)
    flow(poly(140f, 145f, 164f, 147f), Palette.home, b.homeW, phase, forward = true)
}

/** Trait animé dans le sens du courant ; discret quand rien ne circule. */
private fun DrawScope.flow(path: Path, color: Color, power: Double?, phase: Float, forward: Boolean) {
    val active = power != null && kotlin.math.abs(power) >= 5
    drawPath(path, if (active) color.copy(alpha = 0.45f) else Color(0x66808A9C), style = Stroke(5f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    if (active) drawPath(
        path, Color.White,
        style = Stroke(2.2f, cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 10f), if (forward) -phase else phase)),
    )
}
