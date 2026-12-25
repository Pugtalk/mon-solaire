package fr.monsolaire.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

object Palette {
    val background = Color(0xFF0B0E14)
    /** Fond de l'application quand la maison n'achète rien au réseau. */
    val gridFree = Color(0xFF0B4A2B)
    val card = Color(0xFF1C1C1E)
    val raised = Color(0xFF2B2D33)
    val ink = Color(0xFFEFEFEF)
    val muted = Color(0xFFB4B6BB)
    val line = Color(0xFF3A3C42)

    // Une couleur par grandeur, la même dans toute l'application.
    val solar = Color(0xFFD28E05)
    val grid = Color(0xFF338CED)
    val home = Color(0xFF00A888)
}

@Composable
fun SolarTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = darkColorScheme(
        primary = Palette.grid, onPrimary = Color.White,
        background = Palette.background, onBackground = Palette.ink,
        surface = Palette.background, onSurface = Palette.ink, onSurfaceVariant = Palette.muted,
        surfaceContainer = Palette.card, surfaceContainerHigh = Palette.card, surfaceContainerHighest = Palette.raised,
        secondaryContainer = Palette.raised, onSecondaryContainer = Palette.ink,
        outline = Palette.muted, outlineVariant = Palette.line,
    ),
    content = content,
)

@Composable
fun Card(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = Palette.card) {
        Column(Modifier.padding(16.dp), content = content)
    }
}

/** Nombre suivi de son unité en plus petit. */
@Composable
fun Value(text: Pair<String, String>, size: TextUnit = 26.sp, modifier: Modifier = Modifier) = Text(
    buildAnnotatedString {
        append(text.first)
        withStyle(SpanStyle(fontSize = size * 0.6f, fontWeight = FontWeight.Normal)) { append("\u00A0${text.second}") }
    },
    modifier, fontSize = size, fontWeight = FontWeight.SemiBold, maxLines = 1,
)

const val UNKNOWN = "–"

fun watts(w: Double?): Pair<String, String> = when {
    w == null -> UNKNOWN to "W"
    abs(w) >= 9_999.5 -> String.format(Locale.FRANCE, "%.1f", w / 1000) to "kW"
    else -> "${w.roundToInt()}" to "W"
}

fun energy(wh: Double?): Pair<String, String> = when {
    wh == null -> UNKNOWN to "kWh"
    abs(wh) < 999.5 -> "${wh.roundToInt()}" to "Wh"
    abs(wh) < 99_950 -> String.format(Locale.FRANCE, "%.2f", wh / 1000) to "kWh"
    else -> String.format(Locale.FRANCE, "%.0f", wh / 1000) to "kWh"
}

fun euros(v: Double?): Pair<String, String> =
    (v?.let { String.format(Locale.FRANCE, "%.2f", it) } ?: UNKNOWN) to "€"

fun percent(v: Double?): Pair<String, String> = (v?.let { "${(it * 100).roundToInt()}" } ?: UNKNOWN) to "%"

fun Pair<String, String>.flat() = "$first\u00A0$second"
