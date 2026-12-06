package com.oblivian.beat

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.drawscope.DrawScope
import kotlin.math.max
import kotlin.math.min

/** Four lane colours, left to right. In solid style each lane keeps its own colour; in gradient style they blend along the palette. */
class Palette(val name: String, val lanes: List<Color>, val accent: Color)

val Palettes = listOf(
    Palette("Aurora", listOf(Color(0xFFA06BFF), Color(0xFF6C8CFF), Color(0xFF3FB8FF), Color(0xFF3FE6D2)), Color(0xFF8E7BFF)),
    Palette("Ember", listOf(Color(0xFFFF4D6D), Color(0xFFFF7A3D), Color(0xFFFFA62B), Color(0xFFFFD84D)), Color(0xFFFF7A3D)),
    Palette("Emerald", listOf(Color(0xFF2BD98A), Color(0xFF19C2B0), Color(0xFF3EA8FF), Color(0xFF8A7BFF)), Color(0xFF2BD98A)),
    Palette("Sunset", listOf(Color(0xFFFF5E8A), Color(0xFFFF8F5E), Color(0xFFC25EFF), Color(0xFF7A6BFF)), Color(0xFFFF6FA0)),
    Palette("Prism", listOf(Color(0xFFFF5470), Color(0xFFFFC23D), Color(0xFF3DDC97), Color(0xFF4DA3FF)), Color(0xFF4DA3FF)),
)

class BgTheme(val name: String, val top: Color, val bottom: Color)

val Backgrounds = listOf(
    BgTheme("Midnight", Color(0xFF0A0D1F), Color(0xFF05060F)),
    BgTheme("Void", Color(0xFF0B0B0E), Color(0xFF000000)),
    BgTheme("Plum", Color(0xFF1A0B2E), Color(0xFF07030F)),
    BgTheme("Ocean", Color(0xFF06223A), Color(0xFF020912)),
    BgTheme("Crimson", Color(0xFF2A0A14), Color(0xFF0A0206)),
)

/** What the player picked in the Look section. */
class Look(val palette: Palette, val bg: BgTheme, val gradient: Boolean) {
    /** Colour for lane [lane] at [progress] (0 = top of the screen, 1 = on the hit line). */
    fun noteColor(lane: Int, progress: Float): Color {
        val base = palette.lanes[lane.coerceIn(0, 3)]
        if (!gradient) return base
        val other = palette.lanes[(lane + 1).coerceAtMost(3)]
        return lerp(base, other, (1f - progress).coerceIn(0f, 1f) * 0.8f)
    }
}

fun makeLook(prefs: Prefs) = Look(
    Palettes[prefs.palette.coerceIn(0, Palettes.lastIndex)],
    Backgrounds[prefs.background.coerceIn(0, Backgrounds.lastIndex)],
    prefs.gradient
)

/** One spark flying away from a hit. */
class Spark(val x: Float, val y: Float, val vx: Float, val vy: Float, val born: Float, val color: Color)

fun DrawScope.drawBackdrop(look: Look, now: Float, pulse: Float) {
    drawRect(Brush.verticalGradient(listOf(look.bg.top, look.bg.bottom)), Offset.Zero, size)
    // slow breathing glow behind the lanes
    val c = look.palette.accent
    drawRect(
        Brush.radialGradient(
            listOf(c.copy(alpha = 0.10f + 0.06f * pulse), Color.Transparent),
            center = Offset(size.width / 2f, size.height * 0.85f), radius = size.width * 1.1f
        ), Offset.Zero, size
    )
}

fun DrawScope.drawLaneLines(look: Look, hitY: Float, flash: FloatArray, now: Float) {
    val laneW = size.width / 4f
    for (l in 0..3) {
        val since = now - flash[l]
        val glow = if (since in 0f..0.35f) 1f - since / 0.35f else 0f
        if (glow > 0f) {
            val col = look.noteColor(l, 1f)
            drawRect(
                Brush.verticalGradient(listOf(Color.Transparent, col.copy(alpha = 0.30f * glow)), startY = hitY * 0.3f, endY = hitY),
                Offset(l * laneW, 0f), Size(laneW, hitY)
            )
        }
        if (l > 0) drawRect(Color.White.copy(alpha = 0.07f), Offset(l * laneW - 0.5f, 0f), Size(1f, size.height))
    }
}

fun DrawScope.drawHitLine(look: Look, hitY: Float) {
    val c = look.palette.accent
    drawRect(
        Brush.verticalGradient(listOf(Color.Transparent, c.copy(alpha = 0.22f), Color.Transparent), startY = hitY - 40f, endY = hitY + 40f),
        Offset(0f, hitY - 40f), Size(size.width, 80f)
    )
    drawRect(Color.White.copy(alpha = 0.85f), Offset(0f, hitY - 1.5f), Size(size.width, 3f))
}

/** Key pads under the hit line that light up when their lane is pressed. */
fun DrawScope.drawPads(look: Look, hitY: Float, flash: FloatArray, down: BooleanArray, now: Float) {
    val laneW = size.width / 4f
    val top = hitY + 14f
    val padH = size.height - top - 10f
    for (l in 0..3) {
        val since = now - flash[l]
        val lit = if (down[l]) 1f else if (since in 0f..0.2f) 1f - since / 0.2f else 0f
        val col = look.noteColor(l, 1f)
        val x = l * laneW + 6f
        drawRoundRect(
            Brush.verticalGradient(listOf(col.copy(alpha = 0.10f + 0.5f * lit), col.copy(alpha = 0.03f + 0.18f * lit)), startY = top, endY = top + padH),
            Offset(x, top), Size(laneW - 12f, padH), CornerRadius(16f, 16f)
        )
    }
}

/** Draws one note (or the head and body of a held note). [y] is the head's centre, [progress] 0..1 down the screen. */
fun DrawScope.drawNote(look: Look, lane: Int, y: Float, hitY: Float, tileH: Float, holdLen: Float, state: Int, alphaMul: Float = 1f) {
    val laneW = size.width / 4f
    val pad = laneW * 0.09f
    val x = lane * laneW + pad
    val w = laneW - pad * 2f
    val progress = (y / hitY).coerceIn(0f, 1f)
    val dim = (0.35f + 0.65f * progress) * alphaMul
    val broken = state == 2 || state == 4
    val col0 = if (broken) Color(0xFF6B7280) else look.noteColor(lane, progress)
    val col1 = if (broken) Color(0xFF4B5563) else look.noteColor(lane, (progress - 0.35f).coerceAtLeast(0f))
    val round = CornerRadius(tileH * 0.45f, tileH * 0.45f)

    if (holdLen > 0f) {
        // body goes up the screen from the head
        val bodyTop = y - holdLen
        val bodyH = holdLen + tileH / 2f
        val bx = x + w * 0.18f
        val bw = w * 0.64f
        val active = state == 3
        val a = (if (broken) 0.25f else if (active) 0.95f else 0.55f) * dim
        drawRoundRect(
            Brush.verticalGradient(listOf(col1.copy(alpha = a * 0.5f), col0.copy(alpha = a)), startY = bodyTop, endY = y),
            Offset(bx, bodyTop), Size(bw, bodyH), CornerRadius(bw * 0.4f, bw * 0.4f)
        )
        if (active) drawRoundRect(Color.White.copy(alpha = 0.25f), Offset(bx + bw * 0.35f, bodyTop), Size(bw * 0.3f, bodyH), CornerRadius(bw * 0.15f, bw * 0.15f))
    }
    // soft glow, then the note itself with a bright top edge
    if (!broken) drawRoundRect(col0.copy(alpha = 0.18f * dim), Offset(x - 6f, y - tileH / 2f - 6f), Size(w + 12f, tileH + 12f), CornerRadius(tileH * 0.6f, tileH * 0.6f))
    drawRoundRect(
        Brush.verticalGradient(listOf(col1.copy(alpha = dim), col0.copy(alpha = dim)), startY = y - tileH / 2f, endY = y + tileH / 2f),
        Offset(x, y - tileH / 2f), Size(w, tileH), round
    )
    if (!broken) drawRoundRect(Color.White.copy(alpha = 0.28f * dim), Offset(x + w * 0.1f, y - tileH / 2f + 2f), Size(w * 0.8f, max(2f, tileH * 0.16f)), CornerRadius(4f, 4f))
}

fun DrawScope.drawSparks(sparks: List<Spark>, now: Float) {
    for (s in sparks) {
        val age = now - s.born
        if (age < 0f || age > 0.6f) continue
        val k = age / 0.6f
        val a = (1f - k) * (1f - k)
        drawCircle(s.color.copy(alpha = a), radius = 5f * (1f - 0.6f * k) + 1f, center = Offset(s.x + s.vx * age, s.y + s.vy * age + 120f * age * age))
    }
}

fun DrawScope.drawBurst(look: Look, lane: Int, hitY: Float, age: Float) {
    if (age < 0f || age > 0.35f) return
    val k = age / 0.35f
    val laneW = size.width / 4f
    val c = look.noteColor(lane, 1f)
    drawCircle(
        Brush.radialGradient(listOf(c.copy(alpha = 0.55f * (1f - k)), Color.Transparent), center = Offset((lane + 0.5f) * laneW, hitY), radius = laneW * (0.5f + 0.9f * k)),
        radius = laneW * (0.5f + 0.9f * k), center = Offset((lane + 0.5f) * laneW, hitY)
    )
}

fun lerpF(a: Float, b: Float, t: Float) = a + (b - a) * min(1f, max(0f, t))
