package com.hualala.linyu.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hualala.linyu.R

internal val Leaf = Color(0xFF00675E)
internal val Mint = Color(0xFFB0F4D5)
internal val Foam = Color(0xFFF2FFFB)
internal val Ink = Color(0xFF102E2B)
internal val Panel = RoundedCornerShape(24.dp)
internal val ActionShape = RoundedCornerShape(18.dp)

@Composable
internal fun WaterTheme(content: @Composable () -> Unit) {
    val scheme = if (isSystemInDarkTheme()) darkColorScheme(
        primary = Mint, onPrimary = Ink, primaryContainer = Color(0xFF11493F), onPrimaryContainer = Mint,
        surface = Color(0xFF172C2A), background = Color(0xFF0A1C1B), onSurface = Foam, onBackground = Foam,
        surfaceContainer = Color(0xFF213936), onSurfaceVariant = Color(0xFFABC4BD),
        outline = Color(0xFF72918C), outlineVariant = Color(0xFF354E48), error = Color(0xFFFFB6A5)
    ) else lightColorScheme(
        primary = Leaf, onPrimary = Color.White, primaryContainer = Color(0xFFDBF4E9), onPrimaryContainer = Color(0xFF004D43),
        surface = Color.White, background = Color(0xFFF3F7F5), onSurface = Ink, onBackground = Ink,
        surfaceContainer = Color(0xFFECF3F0), onSurfaceVariant = Color(0xFF4C6964),
        outline = Color(0xFF7E9890), outlineVariant = Color(0xFFD4E2DD), error = Color(0xFFAA331E)
    )
    MaterialTheme(colorScheme = scheme) {
        Surface(Modifier.fillMaxSize(), color = scheme.background) { content() }
    }
}

@Composable
internal fun Brand(modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(36.dp).clip(RoundedCornerShape(12.dp)).background(Leaf), contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.ic_drop), null, Modifier.size(36.dp), tint = Color.Unspecified)
        }
        Spacer(Modifier.width(10.dp))
        Text("轻沐", fontSize = 22.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
    }
}

@Composable
internal fun Pool(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    Box(modifier.fillMaxWidth().clip(Panel).background(Brush.linearGradient(listOf(Color(0xFF084D4B), Leaf, Color(0xFF00867C))))) {
        // Layers of water and a rim of reflected light are drawn at viewport resolution.
        Canvas(Modifier.matchParentSize()) {
            val w = size.width
            val h = size.height
            fun wave(y: Float, peak: Float, end: Float, shade: Color) {
                val path = Path().apply {
                    moveTo(0f, h * y)
                    cubicTo(w * .43f, h * (y - .18f), w * .48f, h * (peak + .3f), w * .72f, h * peak)
                    cubicTo(w * .88f, h * (peak - .2f), w * .92f, h * (end - .12f), w, h * end)
                    lineTo(w, h)
                    lineTo(0f, h)
                    close()
                }
                drawPath(path, shade)
            }
            val sun = Offset(w * .805f, h * .45f)
            val r = minOf(w * .085f, h * .183f)
            drawCircle(Color(0xFFFFD891), r, sun)
            drawCircle(Foam.copy(alpha = .26f), r * 1.29f, sun, style = Stroke(1.dp.toPx()))
            drawCircle(Foam.copy(alpha = .12f), r * 1.63f, sun, style = Stroke(1.dp.toPx()))
            wave(.86f, .63f, .40f, Color(0xFF4BBEAB))
            wave(.92f, .69f, .74f, Color(0xFF079D8F))
            wave(1.00f, .89f, .64f, Color(0xFF10786F))
            wave(1.05f, .95f, .89f, Color(0xFF075951))
            for (i in 0..2) {
                val width = (12 - 3 * i).dp.toPx()
                val y = h * (.62f + .065f * i)
                drawLine(Color(0xFFFFF3CE), Offset(sun.x - width, y), Offset(sun.x + width, y),
                    strokeWidth = 1.5.dp.toPx(), cap = StrokeCap.Round)
            }
            for (p in listOf(.63f to .29f, .93f to .16f, .58f to .54f)) {
                val c = Offset(w * p.first, h * p.second)
                val d = 2.6.dp.toPx()
                drawLine(Foam, c - Offset(0f, d), c + Offset(0f, d), 1.3.dp.toPx(), StrokeCap.Round)
                drawLine(Foam, c - Offset(d, 0f), c + Offset(d, 0f), 1.3.dp.toPx(), StrokeCap.Round)
            }
        }
        content()
    }
}

@Composable
internal fun NearbyIcon(modifier: Modifier) {
    val tint = LocalContentColor.current
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val line = Path().apply {
            moveTo(.27f*w,.30f*h)
            lineTo(.75f*w,.72f*h)
            lineTo(.49f*w,.94f*h)
            lineTo(.49f*w,.06f*h)
            lineTo(.75f*w,.28f*h)
            lineTo(.27f*w,.70f*h)
        }
        drawPath(line, tint, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
internal fun Hint(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp, lineHeight = 21.sp)
}

@Composable
internal fun SolidButton(label: String, onClick: () -> Unit, enabled: Boolean = true, busy: Boolean = false) {
    Button(onClick, Modifier.fillMaxWidth().heightIn(min = 56.dp), enabled && !busy, shape = ActionShape) {
        if (busy) {
            CircularProgressIndicator(Modifier.size(18.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
            Spacer(Modifier.width(10.dp))
        }
        Text(label, fontWeight = FontWeight.Bold, fontSize = 17.sp)
    }
}
