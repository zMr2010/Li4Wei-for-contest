package com.fourthward.game.vr

import com.fourthward.game.core.BoxSection
import com.fourthward.game.core.Passage
import com.fourthward.game.core.SliceFrame
import com.fourthward.game.core.StoneRun
import com.fourthward.game.core.StoneWorld
import com.fourthward.game.core.Vec3
import com.fourthward.game.core.Vec4
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** The actual walls and moving blocks come from the same section mesh as chapter two.
 * Only marks attached to a current cut face or passage are drawn here. */
internal object StoneScene {
    private val right = Vec3(1.0, .0, .0)
    private val up = Vec3(.0, 1.0, .0)
    private val forward = Vec3(.0, .0, -1.0)

    fun paint(run: StoneRun, sections: List<BoxSection>, frame: SliceFrame, mesh: PaintedMesh) {
        val floor = -frame.origin.z
        for (section in sections) {
            val name = section.source.id
            if (name.startsWith("vault-bed") || name.startsWith("vault-sky") || name.startsWith("vault-jamb")) continue
            val lo = Vec3(section.vertices.minOf { it.x }, floor, section.vertices.minOf { it.z })
            val hi = Vec3(section.vertices.maxOf { it.x }, floor, section.vertices.maxOf { it.z })
            val a = (hi.x - lo.x) * .5
            val b = (hi.z - lo.z) * .5
            val base = (lo + hi) * .5
            val block = name.startsWith("monolith-")
            if (min(a,b) < .002) continue

            fun mark(n: Vec3, offset: Double, half: Double) {
                if (half < .30) return
                val face = base + n * offset
                val sign = SectionSign(mesh, face + n * .003, up.cross(n), up)
                when {
                    block -> {
                        val id = name.substringAfterLast('-').toInt()
                        val toward = (section.source.center - frame.world(face)).copy(z = .0)
                        val dir = Passage.entries.maxBy { it.unit.dot(toward) }
                        sign.block(id, half, run.face(run.stones[id], dir))
                    }
                    name.startsWith("vault-wall") -> sign.wall(half, null, null, null)
                    else -> {
                        val color = when {
                            name.startsWith("vault-exit") -> SIGNAL
                            name.startsWith("vault-side") -> MINT
                            else -> PAPER
                        }
                        sign.doorFrame(StoneWorld.OVERHEAD, half, color)
                    }
                }
            }
            // Paint only at the door's actual faces, never at the clipped ends of a lintel.
            val bounds=section.source.halfExtents
            val longitudinal = bounds.w < min(bounds.x,bounds.y)
            val visibleSide = if (bounds.x < bounds.y) abs(frame.right.x) else abs(frame.right.y)
            for (side in listOf(-1.0, 1.0)) {
                if (block || !longitudinal && visibleSide>.01 && a < b) mark(right * side, a, b)
                if (block || longitudinal) mark(forward * side, b, a)
            }
        }
        SectionSign(mesh, Vec3(.0, floor, .0), right, forward).passages(run, frame)
    }

    /** Every face has a stable identity count. Shape conveys state even in greyscale. */
    private fun SectionSign.block(id: Int, half: Double, state: StoneRun.Face) {
        val color = when (state) {
            StoneRun.Face.FREE -> SIGNAL
            StoneRun.Face.JAMMED -> CORAL
            StoneRun.Face.FIXED -> PAPER
        }
        val w = half * 1.98
        val k = min(1.0, half / .85)
        val h = StoneWorld.STONE_HEIGHT
        val y = 1.42
        for (height in listOf(.18, h - .18)) {
            rect(.0, height, w, .13, GRAPHITE)
            rect(.0, height, w * .62, .028, color, .002)
        }
        for (i in 0..id) rect((i - id * .5) * .125 * k, 2.14, .068 * k, .14, INK)
        rect(.0, y, 1.39 * k, .88 * k, GRAPHITE)
        rect(.0, y, 1.32 * k, .81 * k, INK, .001)
        for (sign in listOf(-1, 1)) rect(sign * .601 * k, y, .033*k, .69*k, color, .003)
        when (state) {
            StoneRun.Face.FREE -> {
                chevron(.0, y + .122 * k, .293 * k, .0, 1.0, color)
                chevron(.0, y - .120 * k, .293 * k, .0, 1.0, color)
            }
            StoneRun.Face.JAMMED -> letter('X', .0, y, .455 * k, color)
            StoneRun.Face.FIXED -> rect(.0, y, .46 * k, .071 * k, color, .004)
        }
    }

    /** A passage strip is the section of a thin, axis-aligned 4D inlay. */
    private fun SectionSign.strip(frame: SliceFrame, at: Vec4, hx: Double, hy: Double, hw: Double,
                              z: Double, color: Tint) {
        var low = -1e5
        var high = 1e5
        for (i in 0..1) {
            val c = at[i] - frame.origin[i]
            val d = frame.right[i]
            val h = if (i == 0) hx else hy
            if (abs(d) < 1e-8) {
                if (abs(c) > h) return
                continue
            }
            val a = (c - h) / d
            val b = (c + h) / d
            low = max(low, min(a, b))
            high = min(high, max(a, b))
            if (low >= high) return
        }
        val depth = frame.origin.w - at.w
        rect((low + high) * .5, depth, high - low, hw * 2, color, z)
    }

    private fun SectionSign.passages(run: StoneRun, frame: SliceFrame) {
        val course = run.course
        // Show only an intersected track or corridor. Hidden exits must never
        // interrupt the current line, leave a pivot ring or reveal a rotation axis.
        for (bay in course.bays) {
            val center = bay.center
            val directions = course.edges(bay)
            for (dir in directions) {
                if (dir.ordinal % 2 != 0) continue
                val rail = course.onRail(bay, dir)
                if (dir.axis < 2 && abs(frame.right[dir.axis]) < .01) continue
                val half = StoneWorld.SPAN * .5
                val mid = center + dir.unit * half
                val color = when {
                    bay == course.exit || bay + dir == course.exit -> SIGNAL
                    rail -> SIGNAL
                    dir.axis < 2 -> MINT
                    else -> METAL
                }
                fun stripe(width: Double, height: Double, tint: Tint) {
                    strip(frame, mid, if (dir.axis == 0) half else width,
                        if (dir.axis == 1) half else width, if (dir.axis == 2) half else width,
                        height + .00055 * dir.axis, tint)
                }
                if (rail) {
                    stripe(.214, .001, GRAPHITE)
                    stripe(.195, .003, color)
                    stripe(.163, .005, GRAPHITE)
                } else {
                    stripe(.055, .001, GRAPHITE)
                    stripe(.027, .003, color)
                }
            }
        }
    }
}
