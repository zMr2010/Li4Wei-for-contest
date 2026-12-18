package com.fourthward.game.vr

import com.fourthward.game.core.Vec3
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

internal val MINT = argbTint(0x61FFDC)
internal val CORAL = argbTint(0xFF836B)
internal val AXIS_BLUE = argbTint(0x60D7FF)

/** Flat markings on a plane of the current section. Local U/V are unit vectors.
 * All chapters use the same type, arrowhead, turn symbol and door proportions. */
internal class SectionSign(val mesh: PaintedMesh, val at: Vec3, val u: Vec3, val v: Vec3) {
    private val normal = u.cross(v)

    fun rect(x: Double, y: Double, width: Double, height: Double, tint: Tint, lift: Double = 0.0) {
        val center = at + u * x + v * y + normal * lift
        val a = u * (width * .5)
        val b = v * (height * .5)
        mesh.face(listOf(center - a - b, center + a - b, center + a + b, center - a + b), normal, tint)
    }

    fun stroke(x: Double, y: Double, dx: Double, dy: Double, width: Double,
                       tint: Tint, lift: Double) {
        val a = at + u * x + v * y + normal * lift
        val b = a + u * dx + v * dy
        val side = normal.cross(b - a) * (.5 * width / sqrt(dx * dx + dy * dy))
        mesh.face(listOf(a - side, b - side, b + side, a + side), normal, tint)
    }

    fun arc(x: Double, y: Double, radius: Double, width: Double, tint: Tint,
            start: Double = 0.0, end: Double = PI * 2, steps: Int = 20, lift: Double = 0.0) {
        val c = at + u * x + v * y + normal * lift
        fun radial(t: Double) = u * cos(t) + v * sin(t)
        var a = radial(start)
        for (i in 1..steps) {
            val b = radial(start + (end - start) * i / steps)
            val inner = radius - width
            val face = if (inner > 0.0) listOf(c + a * inner, c + a * radius, c + b * radius, c + b * inner)
                else listOf(c, c + a * radius, c + b * radius)
            mesh.face(face, normal, tint)
            a = b
        }
    }

    fun chevron(x: Double, y: Double, size: Double, dx: Double, dy: Double, color: Tint) {
        // Both wings use the same mitred tip, so even a close look shows no notch.
        val center = at + u * x + v * y + normal * .004
        val along = (u * dx + v * dy) * size
        val across = (v * dx - u * dy) * size
        val tip = center + along * .51
        val inner = center + along * .17
        for (side in listOf(1.0, -1.0)) {
            val tail = center + across * side
            val wing = listOf(tip, tail - along * .21, tail - along * .55, inner)
            mesh.face(if (side > 0) wing else wing.reversed(), normal, color)
        }
    }

    fun doorFrame(top: Double, half: Double, color: Tint) {
        rect(0.0, top + .05, 2 * half, .10, INK)
        rect(0.0, top + .036, 1.98 * half, .022, color, .002)
        for (side in listOf(-1.0, 1.0)) {
            val x = side * (half + .063)
            rect(x, top * .5, .102, top, GRAPHITE)
            rect(x, 1.52, .034, 1.29, color, .003)
            rect(x, .46, .034, .46, color, .003)
        }
    }

    fun lamp(x: Double, y: Double, r: Double, on: Boolean) {
        arc(x, y, r, if (on) r else r * .38, if (on) SIGNAL else PAPER, steps = 16, lift = .009)
    }

    fun requirement(rule: String, color: Tint, y: Double, scale: Double) {
        val width = (rule.length * .33 + .16) * scale
        rect(0.0, y, width, .365 * scale, INK, .005)
        for (side in listOf(1.0, -1.0)) {
            rect(side * (width * .5 - .022 * scale), y, .025 * scale, .32 * scale, color, .007)
        }
        for ((i, symbol) in rule.withIndex()) {
            val x = (i - (rule.length - 1) * .5) * .33 * scale
            letter(symbol.uppercaseChar(), x - .065 * scale, y, .175 * scale, PAPER)
            lamp(x + .083 * scale, y, .051 * scale, symbol.isUpperCase())
        }
    }

    fun turn(axis: Char, r: Double) {
        arc(0.0, 0.0, r, r, INK, lift = .002)
        letter(axis, 0.0, 0.0, r * .90, AXIS_BLUE)
        for (offset in listOf(0.0, PI)) {
            arc(0.0, 0.0, r * .89, r * .102, AXIS_BLUE, offset + .16, offset + 2.78, 12, .004)
            val side = cos(offset)
            chevron(-side * r * .76, side * r * .316, r * .192, -side * .36, -side * .93, AXIS_BLUE)
        }
    }

    fun wall(half: Double, left: Boolean?, right: Boolean?, axis: Char?) {
        wallBands(half, ::rect)
        if (axis == null && left == null && right == null) return
        val key = min(.225, half * .235)
        val y = 1.46
        val sign = SectionSign(mesh, at + v * y + normal * .004, u, v)
        sign.rect(0.0, 0.0, key * 7.7, key * 2.32, GRAPHITE)
        sign.rect(0.0, 0.0, key * 7.52, key * 2.1, INK, .002)
        if (axis != null) sign.turn(axis, key)
        for ((i, forward) in listOf(left, right).withIndex()) {
            if (forward == null) continue
            val side = if (i == 0) -1.0 else 1.0
            val tint = if (forward) SIGNAL else METAL
            for (x in listOf(1.77, 2.70)) {
                sign.chevron(side * key * x, 0.0, key * .69, side, 0.0, tint)
            }
        }
    }

    /** Stroke glyphs stay legible in both eyes without a texture billboard. */
    fun letter(c: Char, x: Double, y: Double, height: Double, color: Tint) {
        val unit = height / 24
        fun path(vararg xy: Int) {
            for (i in 2 until xy.size step 2) {
                val dx = (xy[i] - xy[i - 2]) * unit
                val dy = (xy[i + 1] - xy[i - 1]) * unit
                val extra = unit / sqrt(dx * dx + dy * dy)
                stroke(x + xy[i - 2] * unit - extra * dx, y + xy[i - 1] * unit - extra * dy,
                    dx * (1 + extra * 2), dy * (1 + extra * 2), unit * 3.8, color, .009)
            }
        }
        when (c) {
            'A' -> {
                path(-9,-12, -2,12, 2,12, 9,-12)
                path(-5,-4, 5,-4)
            }
            'B' -> {
                path(-8,-12, -8,12, 4,12, 8,8, 8,4, 4,0, 8,-4, 8,-8, 4,-12, -8,-12)
                path(-8,0, 4,0)
            }
            'C' -> path(8,8, 4,12, -4,12, -8,8, -8,-8, -4,-12, 4,-12, 8,-8)
            'D' -> path(-8,-12, -8,12, 2,12, 8,6, 8,-6, 2,-12, -8,-12)
            'X' -> {
                path(-8,12, 8,-12)
                path(-8,-12, 8,12)
            }
            'Y' -> {
                path(-8,12, 0,0, 8,12)
                path(0,0, 0,-12)
            }
            '-' -> path(-7,0, 7,0)
        }
    }
}


/** The same edge bands, cap and three ticks for cut walls and rectangular chambers. */
internal inline fun wallBands(half: Double, rect: (Double,Double,Double,Double,Tint,Double) -> Unit) {
    val span = half * 2 - .036
    rect(0.0, .142, span, .244, GRAPHITE, .0)
    rect(0.0, .252, span, .016, METAL, .002)
    rect(0.0, 2.48, span, .094, INK, .0)
    rect(0.0, 2.48, span * .59, .024, PAPER, .002)
    for (side in listOf(1.0, -1.0)) {
        rect((half - .11) * side, 1.35, .018, 2.1, GRAPHITE, .0)
        for (i in 0..2) rect((half - .20 - i * .054) * side, .37, .025, .079, GRAPHITE, .0)
    }
}
