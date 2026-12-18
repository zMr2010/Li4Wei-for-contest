package com.fourthward.game.vr

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import com.fourthward.game.core.UiThemeMode

/** Draw the plan in the upper 600 × 400 logical units of the game's map panel. */
internal object FoldMapRenderer {
    fun draw(c: Canvas, map: FoldMap, theme: UiThemeMode) {
        Plan(c, theme, map.compact).draw(map)
    }

    private class Plan(val c: Canvas, theme: UiThemeMode, val compact: Boolean) {
        val p = theme.palette
        private val dark = theme == UiThemeMode.DARK
        private val header = if (dark) p.inset else p.selected
        private val white = if (dark) p.ink else p.onSelected
        private val hall = if (dark) 0xff536365.toInt() else 0xffd8e2de.toInt()
        private val paper = if (dark) 0xff192022.toInt() else 0xfffafaf4.toInt()
        private val edge = if (dark) 0xff98acab.toInt() else 0xff536660.toInt()
        private val green = if (dark) 0xff63e9c2.toInt() else 0xff08705c.toInt()
        private val red = if (dark) 0xffff8979.toInt() else 0xffb13c2e.toInt()
        private val black = 0xff15272c.toInt()
        private val cyan = 0xff7ff4e2.toInt()
        private val blue = 0xff7bdeff.toInt()
        private val brush = Paint(Paint.ANTI_ALIAS_FLAG)

        private fun fill(color: Int) = brush.apply {
            this.color = color
            style = Paint.Style.FILL
        }

        private fun pen(color: Int, width: Float) = brush.apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeWidth = width
        }

        fun draw(map: FoldMap) {
            c.save()
            c.clipPath(Ink.cutShape(FoldMap.WIDTH_DP.toFloat(), map.visibleHeightDp.toFloat(), 8f))
            c.drawRect(0f, 0f, 600f, 45f, fill(header))
            c.drawRect(12f, 9f, 62f, 36f, fill(p.accent))
            Ink.center(c, "地图", 37f, 22f, Ink.paint(16f, p.onAccent, true))
            Ink.fitLine(c, map.title, 74f, 29f, 210f, Ink.paint(19f, white, true))
            val oblique = !map.xw.current && !map.yw.current
            val angle = if (oblique) "斜切  ${map.angle}°" else "切片  ${map.angle}°"
            Ink.center(c, angle, 346f, 22f, Ink.paint(16f, white, true))
            Ink.center(c, "↑  入关正前方  −W", 510f, 22f, Ink.paint(15f, white, true))
            layer(map.xw, 10f, oblique)
            layer(map.yw, 304f, oblique)
            if (map.stone) stoneLegend(map)
            else if (!compact) {
                legend()
                circuits(10f, "当前灯态", map.lamps)
                circuits(304f, "出口要求", map.target)
            }
            c.restore()
        }

        private fun layer(layer: FoldMap.Layer, x: Float, oblique: Boolean) {
            val end = x + 286f
            val active = layer.current
            val bg = if (active) header else p.inset
            val fg = if (active) white else p.ink
            c.drawRect(x, 52f, end, 319f, fill(paper))
            c.drawRect(x, 52f, end, 80f, fill(bg))
            c.drawRect(x, 52f, end, 319f, pen(if (active) p.ink else p.line, if (active) 1.6f else .9f))
            val axis = if (layer.yAxis) "Y–W" else "X–W"
            val fixed = if (layer.yAxis) "X" else "Y"
            Ink.text(c, axis, x + 10f, 72f, Ink.paint(17f, fg, true, true))
            Ink.text(c, "固定 $fixed = ${layer.fixed}", x + 65f, 71f, Ink.paint(14f, fg, true))
            val status = when {
                active -> "当前切面"
                oblique -> "正交投影"
                else -> "参考切面"
            }
            if (active) c.drawRect(end - 78f, 55f, end - 5f, 77f, fill(p.accent))
            Ink.center(c, status, end - 41f, 66f, Ink.paint(14f, if (active) p.onAccent else fg, true))

            // Solid links are real doors within this layer. Cross-layer paths terminate in
            // blue rotation marks, so a room beyond the slice cannot become a fake neighbor.
            for ((from, to, _, rail) in layer.passages) {
                val a = layer.rooms.getValue(from).point
                val b = layer.rooms.getValue(to).point
                c.drawLine(a.x, a.y, b.x, b.y, pen(edge, 16f))
                c.drawLine(a.x, a.y, b.x, b.y, pen(hall, 13f))
                if (rail) track(a.x, a.y, b.x, b.y)
            }
            for (room in layer.rooms.values) tile(room, layer.player.point)
            for ((from, to, gate) in layer.passages) {
                if (gate == FoldMap.Gate.NONE) continue
                val a = layer.rooms.getValue(from).point
                val b = layer.rooms.getValue(to).point
                barrier((a.x + b.x) / 2, (a.y + b.y) / 2, a.x == b.x, gate == FoldMap.Gate.OPEN)
            }
            for (stone in layer.blocks) block(stone.point.x, stone.point.y, stone.number, stone.moving)
            marker(layer.player.point.x, layer.player.point.y, layer.player.bearing)
        }

        private fun tile(room: FoldMap.Room, player: FoldMap.Point) {
            val x = room.point.x
            val y = room.point.y
            val rect = RectF(x - 18.5f, y - 18.5f, x + 18.5f, y + 18.5f)
            val bg = when {
                room.station != null -> black
                room.exit -> black
                else -> p.raised
            }
            c.drawRoundRect(rect, 4f, 4f, fill(bg))
            c.drawRoundRect(rect, 4f, 4f, pen(edge, 1.3f))
            if (room.occupied) {
                rect.inset(-1f, -1f)
                c.drawRoundRect(rect, 5f, 5f, pen(black, 4f))
                c.drawRoundRect(rect, 5f, 5f, pen(p.accent, 2.6f))
            }
            // Keep the station letter out of the enlarged position marker.
            val offset = room.labelOffset(player) * if (compact) 1.1f else 1f
            val baseline = y + offset
            val type = if (offset == 0f) 17f else 12f
            when {
                room.station != null -> {
                    val label = room.station.ifEmpty { "—" }
                    Ink.center(c, label, x, baseline, Ink.paint(type, cyan, true, mono = true))
                }
                room.start -> Ink.center(c, "起", x, baseline, Ink.paint(type, p.ink, true))
                room.exit -> flag(x, baseline, if (offset == 0f) 1f else .62f)
            }
            if (room.crossLayer) {
                // Keep the alternate doorway clear of the moving marker in a corner.
                val side = if (room.occupied && player.x > x) -1f else 1f
                rotation(x + side * 15.5f, y - 15.5f)
            }
        }

        private fun barrier(x: Float, y: Float, vertical: Boolean, open: Boolean) {
            c.save()
            c.translate(x, y)
            if (vertical) c.rotate(90f)
            if (compact) c.scale(1.2f, 1.2f)
            if (!open) c.drawRect(-2.3f, -10f, 2.3f, 10f, fill(red))
            for (side in listOf(-1f, 1f)) {
                val middle = side * 10f
                c.drawRect(-3.7f, middle - 3f, 3.7f, middle + 3f, fill(if (open) green else red))
            }
            c.restore()
        }

        private fun rotation(x: Float, y: Float) {
            c.drawCircle(x, y, 7.1f, fill(black))
            val oval = RectF(x - 4.6f, y - 4.6f, x + 4.6f, y + 4.6f)
            for (start in listOf(18f, 198f)) {
                c.drawArc(oval, start, 135f, false, pen(blue, 1.7f))
            }
            c.drawCircle(x, y, 1.4f, fill(blue))
        }

        private fun flag(x: Float, y: Float, scale: Float) {
            c.save()
            c.translate(x, y)
            c.scale(scale, scale)
            c.drawRect(-7f, -9f, -5f, 9f, fill(p.accent))
            c.drawPath(Path().apply {
                moveTo(-6f, -9f)
                lineTo(9f, -9f)
                lineTo(6f, -4f)
                lineTo(9f, 1f)
                lineTo(-6f, 1f)
                close()
            }, fill(p.accent))
            c.restore()
        }

        private fun marker(x: Float, y: Float, bearing: Int?) {
            c.save()
            c.translate(x, y)
            if (compact) c.scale(1.2f, 1.2f)
            c.drawCircle(0f, 0f, 8f, fill(black))
            c.drawCircle(0f, 0f, 6.7f, fill(p.accent))
            if (bearing == null) {
                c.drawCircle(0f, 0f, 2.3f, fill(black))
                c.restore()
                return
            }
            c.rotate(bearing.toFloat())
            c.drawPath(Path().apply {
                moveTo(0f, -5.5f)
                lineTo(4.3f, 4f)
                lineTo(0f, 2.2f)
                lineTo(-4.3f, 4f)
                close()
            }, fill(black))
            c.restore()
        }

        private fun track(x: Float, y: Float, endX: Float, endY: Float) {
            val dx = if (x == endX) 3.4f else 0f
            val dy = if (x == endX) 0f else 3.4f
            c.drawLine(x, y, endX, endY, pen(black, 13f))
            c.drawLine(x - dx, y - dy, endX - dx, endY - dy, pen(p.accent, 2f))
            c.drawLine(x + dx, y + dy, endX + dx, endY + dy, pen(p.accent, 2f))
        }

        /** The strokes match the count on each stone face in the room. */
        private fun block(x: Float, y: Float, number: Int, moving: Boolean) {
            val box = RectF(x - 12f, y - 12f, x + 12f, y + 12f)
            c.drawRoundRect(box, 2f, 2f, fill(black))
            c.drawRoundRect(box, 2f, 2f, pen(if (moving) cyan else p.accent, if (moving) 3f else 2f))
            for (i in 0 until number) {
                val line = x + (i - (number - 1) * .5f) * 5.5f
                c.drawLine(line, y - 6f, line, y + 6f, pen(if (moving) cyan else p.accent, 3f))
            }
        }

        private fun stoneLegend(map: FoldMap) {
            val y = 341f
            val label = Ink.paint(14f, p.ink, true)
            marker(23f, y, 30)
            Ink.text(c, "位置与朝向", 39f, y + 5f, label)
            block(149f, y, 2, false)
            Ink.text(c, "石块", 169f, y + 5f, label)
            track(222f, y, 252f, y)
            Ink.text(c, "轨道", 261f, y + 5f, label)
            rotation(322f, y)
            Ink.text(c, "跨层口", 336f, y + 5f, label)
            Ink.center(c, "起", 416f, y, Ink.paint(15f, p.ink, true))
            Ink.text(c, "入口", 432f, y + 5f, label)
            c.drawRoundRect(510f, y - 11f, 534f, y + 11f, 3f, 3f, fill(black))
            flag(522f, y, .83f)
            Ink.text(c, "终点", 542f, y + 5f, label)
            c.drawRect(10f, 362f, 590f, 392f, fill(p.inset))
            Ink.text(c, "竖线数量与石面一致", 22f, 382f, label)
            Ink.text(c, "只显示穿过你所在位置的两层", 201f, 382f, label)
            val left = map.xw.rooms.values.any { it.exit }
            val right = map.yw.rooms.values.any { it.exit }
            val flag = when {
                left && right -> "两图都有金旗"
                left -> "金旗在左图"
                right -> "金旗在右图"
                else -> "金旗在其他层"
            }
            Ink.center(c, flag, 528f, 377f, label)
        }

        private fun legend() {
            val y = 339f
            val label = Ink.paint(13f, p.ink, true)
            marker(22f, y, 30)
            Ink.text(c, "位置与朝向", 36f, y + 5f, label)
            c.drawRoundRect(121f, y - 10f, 145f, y + 10f, 3f, 3f, fill(black))
            Ink.center(c, "A", 133f, y, Ink.paint(15f, cyan, true))
            Ink.text(c, "灯台", 151f, y + 5f, label)
            barrier(207f, y, false, false)
            Ink.text(c, "门关闭", 216f, y + 5f, label)
            barrier(275f, y, false, true)
            Ink.text(c, "门开启", 284f, y + 5f, label)
            rotation(348f, y)
            Ink.text(c, "跨层口", 362f, y + 5f, label)
            Ink.center(c, "起", 441f, y, Ink.paint(15f, p.ink, true))
            Ink.text(c, "入口", 457f, y + 5f, label)
            c.drawRoundRect(519f, y - 11f, 543f, y + 11f, 3f, 3f, fill(black))
            flag(531f, y, .82f)
            Ink.text(c, "终点", 550f, y + 5f, label)
        }

        private fun circuits(x: Float, label: String, rule: String) {
            c.drawRect(x, 359f, x + 286f, 392f, fill(p.inset))
            Ink.text(c, label, x + 10f, 381f, Ink.paint(14f, p.ink, true))
            val letter = Ink.paint(17f, p.ink, true, true)
            rule.forEachIndexed { index, ch ->
                val cx = x + 93f + index * 52f
                Ink.center(c, ch.uppercase(), cx, 375f, letter)
                if (ch.isUpperCase()) c.drawCircle(cx + 16f, 375f, 6f, fill(green))
                else c.drawCircle(cx + 16f, 375f, 5f, pen(p.muted, 2f))
            }
        }
    }
}
