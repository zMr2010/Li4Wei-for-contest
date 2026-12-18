package com.fourthward.game.vr

import com.fourthward.game.core.BoxSection
import com.fourthward.game.core.FoldWorld
import com.fourthward.game.core.FourthwardGame
import com.fourthward.game.core.SphereSection
import com.fourthward.game.core.Vec3
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.sqrt

/** In-world lamps, door inscriptions and wayfinding on the actual architectural section.
 * Everything below is in metres in (s,Z,W), independent of head pose and the occupied room. */
internal object FoldScene {
    private val up = Vec3(0.0, 1.0, 0.0)
    private val across = Vec3(1.0, 0.0, 0.0)
    private val depth = Vec3(0.0, 0.0, 1.0)
    private val directions = listOf(across, across * -1.0, depth, depth * -1.0)
    private val ink = INK
    private val slate = GRAPHITE
    private val nickel = METAL
    private val paper = PAPER
    private val mint = MINT
    private val coral = CORAL
    private val amber = SIGNAL

    fun paint(game: FourthwardGame, sections: List<BoxSection>, mesh: PaintedMesh) {
        val run = game.foldRun ?: return
        val puzzle = run.puzzle
        val frame = game.frame
        val centers = puzzle.nodes.keys.associateWith { FoldWorld.center(puzzle, it) }
        val lintels = sections.associateBy { it.source.id }
        val floor = -frame.origin.z
        for ((a, b, rule) in puzzle.paths) {
            val lintel = lintels["fold-lintel-$a-$b"] ?: continue
            val delta = centers.getValue(b) - centers.getValue(a)
            val along = if (delta.w != 0.0) depth * sign(delta.w) else {
                val incidence = delta.dot(frame.right) / FoldWorld.SPACING
                // A slice contained in the wall's thickness has no front/back portal faces.
                if (abs(incidence) < .01) continue
                across * sign(incidence)
            }
            mesh.door(lintel, along, floor, rule, run.matches(rule), b == puzzle.exit)
        }

        val horizontal = if (abs(frame.right.x) >= abs(frame.right.y)) 0 else 1
        val transverse = 1 - horizontal
        for ((id, center) in centers) {
            // The intersection of a horizontal 3-ball and the current XYW section is a disk.
            // Its radius is also the real space left in which the switch can be operated.
            val d = frame.signedDistance(center)
            val r2 = FoldWorld.REACH * FoldWorld.REACH - d * d
            if (r2 <= .0001) continue
            val radius = sqrt(r2)
            val at = frame.local(center)
            val ports = puzzle.ports[id]
            val code = if (ports == null) "" else game.foldPort(id)
            val other = if (horizontal == 0) ports?.second else ports?.first
            var change = !other.isNullOrEmpty() && other != code
            val exits = mutableMapOf<Vec3, Boolean>()
            for ((a, b) in puzzle.paths) {
                val next = when (id) {
                    a -> b
                    b -> a
                    else -> continue
                }
                val delta = centers.getValue(next) - center
                when {
                    delta.w != 0.0 -> exits[depth * sign(delta.w)] = a == id
                    delta[transverse] != 0.0 -> change = true
                    else -> exits[across * sign(delta.dot(frame.right))] = a == id
                }
            }
            val turn = if (!change) null else if (horizontal == 0) 'Y' else 'X'
            if (ports != null) mesh.station(at, radius, code, run::lit)
            if (radius < .25) continue
            val pad = mesh.floor(at + up * .005)
            if (id == puzzle.start) pad.arc(0.0, 0.0, radius * .68, .048, amber)
            if (turn != null && ports == null && id != puzzle.exit) {
                // One unambiguous pivot at the centre of the chamber. Read the axis from
                // the approach, even when that approach is through a lateral doorway.
                val approach = exits.entries.firstOrNull { !it.value }?.key
                    ?: exits.keys.firstOrNull() ?: depth
                val mark = SectionSign(mesh, at + up * .012, up.cross(approach), approach * -1.0)
                mark.turn(turn, radius * .95)
            } else if (turn != null) {
                // Keep the two axis labels outside the lamp pedestal.
                val offset = radius * .72
                for (side in listOf(1.0, -1.0)) {
                    val mark = SectionSign(mesh, at + depth * (side * offset) + up * .016,
                        across * side, depth * -side)
                    mark.turn(turn, min(.17, radius * .20))
                }
            }

            // Route paint is authored in the chambers, never attached to the player.
            // The lintel arrows always keep the link's authored direction even on the way back.
            val wallDistance = FoldWorld.SPACING * .5 - FoldWorld.HALF_THICKNESS
            val sectionCenter = frame.world(at)
            for (out in directions) {
                if (out in exits) continue
                val halfWidth: Double
                val wall: Vec3
                if (out.z != 0.0) {
                    wall = at + out * wallDistance
                    halfWidth = wallDistance - abs(d)
                } else {
                    // Intersect the ray with the inner face, rejecting a hit beyond its end.
                    val axis = frame.right[horizontal]
                    val plane = center[horizontal] + sign(out.x * axis) * wallDistance
                    val hit = at + across * ((plane - sectionCenter[horizontal]) / axis)
                    if (abs(frame.world(hit)[transverse] - center[transverse]) >= wallDistance) continue
                    wall = hit
                    halfWidth = wallDistance
                }
                val n = out * -1.0
                val right = up.cross(n)
                val panel = SectionSign(mesh, wall + n * .004, right, up)
                // Cross products may carry a signed zero. Dot tests avoid relying on
                // data-class equality of +0.0 and -0.0 for left/right directions.
                val leftExit = exits.entries.firstOrNull { it.key.dot(right) < -.9 }?.value
                val rightExit = exits.entries.firstOrNull { it.key.dot(right) > .9 }?.value
                panel.wall(halfWidth, leftExit, rightExit, turn)
            }
            // Recessed ceiling cassettes make successive rooms legible at a distance.
            val ceiling = SectionSign(mesh, at + up * (FoldWorld.CEILING - .005), across, depth)
            val size = min(.65, radius)
            ceiling.rect(0.0, 0.0, size * 2, size, ink)
            for (side in listOf(-1.0, 1.0)) {
                ceiling.rect(0.0, side * size * .28, size * 1.8, .042, if (ports == null) paper else mint, .003)
            }
        }
    }

    /** Use the clipped lintel's actual span. Near a corner even a wide W door may be a slit. */
    private fun PaintedMesh.door(lintel: BoxSection, along: Vec3, floor: Double,
                                rule: String, open: Boolean, exit: Boolean) {
        val right = up.cross(along)
        val points = lintel.vertices
        val low = points.minOf { it.dot(right) }
        val high = points.maxOf { it.dot(right) }
        val half = (high - low) * .5
        if (half < .09) return
        val base = up * floor + right * ((low + high) * .5)
        val ends = listOf(points.minOf { it.dot(along) }, points.maxOf { it.dot(along) })
        val color = when {
            !open -> coral
            rule.isNotEmpty() -> mint
            exit -> amber
            else -> paper
        }
        for ((index, distance) in ends.withIndex()) {
            val front = if (index == 0) -1.0 else 1.0
            val n = along * front
            val foot = base + along * distance + n * .006
            val frame = SectionSign(this, foot, right * front, up)
            val top = FoldWorld.DOOR_HEIGHT
            frame.doorFrame(top, half, color)
            if (rule.isNotEmpty() && half > .34) {
                val fit = (2 * half - .04) / (rule.length * .33 + .16)
                frame.requirement(rule, color, top + .207, min(1.0, fit))
                if (!open) {
                    // Duplicate the high sign on the closed shutter at standing eye level.
                    frame.rect(0.0, 1.19, .034, 2.36, ink)
                    for (y in listOf(.30, 2.10)) {
                        frame.rect(0.0, y, 2 * half, .11, slate, .003)
                        frame.rect(0.0, y, half * 1.66, .018, coral, .006)
                    }
                    frame.requirement(rule, color, 1.45, min(1.45, fit))
                }
            }
            if (half > .34) {
                val track = SectionSign(this, foot + up * .008, right, along)
                // Warm arrowheads lead into the route, the cool return stripe faces back.
                val advance = front < 0.0
                val tint = if (!open) coral else if (advance) amber else nickel
                val sign = if (advance) -1.0 else 1.0
                track.rect(0.0, sign * .04, half * 1.97, .052, tint)
                track.chevron(0.0, sign * .26, .16, 0.0, 1.0, tint)
                track.chevron(0.0, sign * .43, .16, 0.0, 1.0, tint)
            }
        }
    }

    private fun PaintedMesh.floor(at: Vec3) = SectionSign(this, at, across, depth * -1.0)

    fun paintGoalRing(mesh: PaintedMesh, goal: SphereSection, tint: Tint) {
        // A grazing section can be smaller than the feet of the flagpole.
        if (goal.radius < .09) return
        mesh.floor(goal.center + up * .005).arc(
            0.0, 0.0, goal.radius, min(.024, goal.radius * .08), tint, steps = 40,
        )
    }

    /** Low, open pedestal. The dark core has a different correctly handed face on each side.
     * Its top stays below one metre, including when the player walks through the centre. */
    private fun PaintedMesh.station(at: Vec3, radius: Double, code: String, lit: (Char) -> Boolean) {
        val k = radius / FoldWorld.REACH
        val color = if (code.isEmpty()) nickel else mint
        val base = floor(at + up * .006)
        base.arc(0.0, 0.0, radius, .11 * k, ink, steps = 40)
        for (i in 0..3) {
            val start = i * PI / 2
            base.arc(0.0, 0.0, radius - .023 * k, .045 * k, color, start + .046, start + 1.525, 10, .002)
        }
        if (k < .16) return
        val size = .235 * k
        housing(at + up * .003, size * 1.37, size * 1.37, .052, slate)
        housing(at + up * .055, size * 1.23, size * 1.23, .032, ink)
        floor(at + up * .088).arc(0.0, 0.0, size * .91, size * .11, color)
        val letters = code.ifEmpty { "-" }
        val mid = at + up * .74
        val half = (if (letters.length == 1) .15 else .215) * k
        box(mid, Vec3(half, .194 * k, half), ink)
        housing(mid + up * (.194 * k), half, half, .016 * k, nickel)
        floor(mid + up * (.212 * k)).arc(0.0, 0.0, half * .77, .020 * k, color)
        for (normal in directions) {
            val front = SectionSign(this, mid + normal * (half + .002), up.cross(normal), up)
            front.rect(0.0, .172 * k, half * 1.85, .015 * k, color)
            front.rect(0.0, -.172 * k, half * 1.85, .015 * k, color)
            for ((i, letter) in letters.withIndex()) {
                val x = (i - (letters.length - 1) * .5) * .195 * k
                front.letter(letter, x, .049 * k, .171 * k, color)
                if (letter != '-') front.lamp(x, -.101 * k, .043 * k, lit(letter))
            }
            // Separated light rods leave the room and floor visible through the core.
            val foot = at + normal * (size * .51)
            line(foot + up * .097, foot + up * .42, .013 * k, color)
            line(foot + up * .452, foot + up * .509, .013 * k, paper)
        }
    }

    /** A directional coordinate system on a real wall, sign or pad. All offsets are metres. */
}
