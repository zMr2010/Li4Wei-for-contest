package com.fourthward.game.vr

import android.graphics.Canvas
import android.graphics.Paint
import com.fourthward.game.core.UiThemeMode
import kotlin.math.cos
import kotlin.math.sin

/** Uses the same 600 × 400 card, typography and focus behaviour as the two floor plans. */
internal object SectionMapRenderer {
    fun draw(c: Canvas, map: SectionMap, theme: UiThemeMode) {
        val p = theme.palette
        val ink = Paint(Paint.ANTI_ALIAS_FLAG)
        fun fill(color: Int) = ink.apply { this.color = color; style = Paint.Style.FILL }
        fun line(color: Int, width: Float) = ink.apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeWidth = width
        }
        c.save()
        c.clipPath(Ink.cutShape(600f, 400f, 8f))
        c.drawRect(0f, 0f, 600f, 48f, fill(p.selected))
        c.drawRect(12f, 10f, 82f, 38f, fill(p.accent))
        Ink.center(c, "截面图", 47f, 24f, Ink.paint(17f, p.onAccent, true))
        Ink.fitLine(c, map.title, 96f, 31f, 360f, Ink.paint(20f, p.onSelected, true))
        Ink.center(c, "${map.angle}°", 532f, 24f, Ink.paint(22f, p.onSelected, true, mono = true))
        c.drawRect(10f, 58f, 288f, 314f, fill(p.raised))
        c.drawRect(296f, 58f, 590f, 314f, fill(p.raised))
        Ink.center(c, "切片方向", 149f, 80f, Ink.paint(17f, p.muted, true))
        Ink.center(c, "当前截面", 443f, 80f, Ink.paint(17f, p.muted, true))
        c.drawCircle(149f, 205f, 78f, line(p.line, 1.5f))
        c.drawLine(63f, 205f, 235f, 205f, line(p.line, 1.5f))
        c.drawLine(149f, 119f, 149f, 291f, line(p.line, 1.5f))
        Ink.center(c, "90°", 255f, 205f, Ink.paint(16f, p.muted, true))
        Ink.center(c, "0°", 149f, 109f, Ink.paint(16f, p.muted, true))
        val radians = Math.toRadians(map.angle.toDouble())
        val x = sin(radians).toFloat() * 78f
        val y = -cos(radians).toFloat() * 78f
        c.drawLine(149f - x, 205f - y, 149f + x, 205f + y, line(p.success, 5f))
        c.drawCircle(149f + x, 205f + y, 8f, fill(p.ink))
        c.drawCircle(149f + x, 205f + y, 5f, fill(p.accent))
        if (map.shapes.isEmpty()) {
            Ink.center(c, "当前切片未经过物体", 443f, 205f, Ink.paint(21f, p.ink, true))
        }
        for (s in map.shapes) {
            val cx = 443f + s.x
            val cy = 205f + s.y
            val w = s.width / 2f
            val h = s.height / 2f
            if (s.round) {
                c.drawCircle(cx, cy, w, fill(p.inset))
                c.drawCircle(cx, cy, w, line(p.success, 3f))
            } else {
                c.drawRect(cx - w, cy - h, cx + w, cy + h, fill(p.inset))
                c.drawRect(cx - w, cy - h, cx + w, cy + h, line(p.success, 3f))
            }
        }
        for ((i, degrees) in map.targets.withIndex()) {
            val x0 = 10f + i * 196f
            val active = i == map.observed
            val label = when {
                i < map.observed -> "已观察"
                active -> "观察"
                else -> "待观察"
            }
            c.drawRect(x0, 324f, x0 + 188f, 390f, fill(if (active) p.accent else p.inset))
            Ink.center(c, "$label  $degrees°", x0 + 94f, 357f,
                Ink.paint(20f, if (active) p.onAccent else p.ink, active))
        }
        c.restore()
    }
}
