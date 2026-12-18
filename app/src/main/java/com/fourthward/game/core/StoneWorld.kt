package com.fourthward.game.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** The path drawing is compiled into solid 4D walls, never used to teleport a player. */
internal class StoneWorld private constructor(val course: StoneCourse) {
    private val masonry = ArrayList<Box4>()
    private val obstructions = ArrayList<Box4>()

    private fun slab(id: String, foot: Vec4, half: Vec4, bottom: Double, top: Double, tint: Int) {
        val box = Box4("$id-${masonry.size}", foot + Vec4.Z * ((top + bottom) * .5),
            half + Vec4.Z * ((top - bottom) * .5), colorArgb = tint)
        masonry.add(box)
        if (bottom < 0 && top > 0) obstructions.add(box)
    }

    init {
        val points = course.bays.map { it.center }
        val low = Vec4(points.minOf { it.x }, points.minOf { it.y }, .0, points.minOf { it.w })
        val high = Vec4(points.maxOf { it.x }, points.maxOf { it.y }, .0, points.maxOf { it.w })
        val middle = (low + high) * .5
        val outer = (high - low) * .5 + (Vec4.X + Vec4.Y + Vec4.W) * (SPAN / 2 + .28)
        slab("vault-bed", middle, outer, -.30, -.06, SectionPalette.FLOOR)
        slab("vault-sky", middle, outer, HEIGHT, HEIGHT + .30, SectionPalette.CEILING)

        val rim = SPAN * .5 + .02
        val support = (rim - OPEN) * .5
        val wall = SectionPalette.WALL
        for (bay in course.bays) for (dir in Passage.entries) {
            val neighbor = bay + dir
            if (neighbor in course.bays && dir.ordinal % 2 == 1) continue  // shared face
            val face = bay.center + dir.unit * (SPAN * .5)
            val thickness = when (dir.axis) { 0 -> Vec4.X; 1 -> Vec4.Y; else -> Vec4.W } * .12
            val u = if (dir.axis == 0) Vec4.Y else Vec4.X
            val v = if (dir.axis == 2) Vec4.Y else Vec4.W
            if (dir !in course.edges(bay)) {
                slab("vault-wall", face,
                    thickness + (u + v) * rim, -.16, HEIGHT + .1, wall)
                continue
            }
            // There are two transverse axes. Omitting either pair of piers leaves a diagonal bypass.
            for (sign in listOf(-1, 1)) {
                val shift = sign * (support + OPEN)
                slab("vault-jamb", face + u * shift, thickness + u * support + v * rim,
                    -.16, HEIGHT + .1, SectionPalette.FRAME)
                slab("vault-jamb", face + v * shift, thickness + v * support + u * OPEN,
                    -.16, HEIGHT + .1, SectionPalette.FRAME)
            }
            val trim = when {
                bay == course.exit || neighbor == course.exit -> "vault-exit"
                dir.axis < 2 -> "vault-side"
                else -> "vault-lintel"
            }
            slab(trim, face, thickness + (u + v) * OPEN, OVERHEAD, HEIGHT + .1, SectionPalette.LINTEL)
        }
    }

    fun world(centers: List<Vec4>): World4 {
        val stones = centers.mapIndexed { i, center ->
            Box4("monolith-$i", center + Vec4.Z * (STONE_HEIGHT / 2),
                Vec4(HALF, HALF, STONE_HEIGHT / 2, HALF), colorArgb = SectionPalette.FRAME)
        }
        return World4(masonry + stones, listOf(course.goal))
    }

    // A slice alone has zero thickness in the hidden direction. Also sweep the avatar's
    // clearance on that axis so a player cannot graze a vanishing corner to bypass a rock.
    fun blocks(start: Vec4, end: Vec4, radius: Double): Boolean {
        for (wall in obstructions) {
            val h = wall.halfExtents
            if (sweeps(start, end, wall.center, h.x + radius, h.y + radius, h.w + radius)) return true
        }
        return false
    }

    companion object {
        const val SPAN = 3.20
        const val HALF = 1.22
        const val OPEN = 1.29
        const val STONE_HEIGHT = 2.64
        const val OVERHEAD = 3.06
        const val HEIGHT = 5.40

        fun build(course: StoneCourse) = StoneWorld(course)

        /** Continuous segment test against a padded horizontal box in X, Y and W. */
        fun sweeps(a: Vec4, b: Vec4, center: Vec4, x: Double, y: Double, w: Double): Boolean {
            var enter = 0.0
            var leave = 1.0
            for (i in 0..3) {
                if (i == 2) continue
                val half = when (i) { 0 -> x; 1 -> y; else -> w }
                val start = a[i] - center[i]
                val delta = b[i] - a[i]
                if (abs(delta) < 1e-10) {
                    if (abs(start) > half) return false
                } else {
                    val p = (-half - start) / delta
                    val q = (half - start) / delta
                    enter = max(enter, min(p, q))
                    leave = min(leave, max(p, q))
                    if (enter > leave) return false
                }
            }
            return true
        }
    }
}
