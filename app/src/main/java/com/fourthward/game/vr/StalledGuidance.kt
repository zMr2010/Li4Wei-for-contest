package com.fourthward.game.vr

import com.fourthward.game.core.*
import kotlin.math.*

/** A short instruction at the player's feet, independent of the real section markers. */
internal sealed interface GuidanceCue {
    data class Walk(val delta: Vec3) : GuidanceCue
    data class Turn(val direction: Double) : GuidanceCue
}

internal class StalledGuidance {
    private var checkpointCount = -1
    private var observation = -1
    private var route = emptyList<Vec4>()
    private var elapsed = 0.0
    private var sampleIn = 0.0
    private var bestRemaining = Double.POSITIVE_INFINITY
    private var cue: GuidanceCue? = null
    private val stalled get() = elapsed >= 180.0
    val reveal get() = ((elapsed - 180.0) / 2.0).coerceIn(0.0, 1.0)

    fun reset() { checkpointCount = -1 }

    fun update(game: FourthwardGame, dt: Double, active: Boolean): GuidanceCue? {
        if (game.completed) return null
        val reached = game.completedCheckpointIds
        if (checkpointCount != reached.size || observation != game.observationStep) {
            checkpointCount = reached.size
            observation = game.observationStep
            route = routeFor(game, reached)
            elapsed = 0.0
            sampleIn = 0.0
            bestRemaining = Double.POSITIVE_INFINITY
            cue = null
        }
        if (!active) return null
        elapsed += dt
        sampleIn -= dt
        if (sampleIn > 0.0) return cue
        sampleIn = .20

        val geometry = game.level.geometryTopic
        val feet = game.playerFootWorld()
        if (geometry != null) {
            val degrees = GeometryExhibits.observations(geometry)[observation].angleDegrees
            val error = Math.IEEEremainder(Math.toRadians(degrees) - game.frame.angleRadians, 2 * PI)
            progress(abs(error), Math.toRadians(12.0))
            cue = if (stalled && abs(error) > Math.toRadians(5.0)) GuidanceCue.Turn(sign(error)) else null
        } else if (game.level.motionTopic != null) {
            // Recover the original observation plane even after translating in the hidden Y dimension.
            val normal = SliceFrame(game.level.startAngleRadians).normal
            val offset = (feet - game.level.start).dot(normal)
            val error = Math.IEEEremainder(game.level.startAngleRadians - game.frame.angleRadians, PI)
            progress(abs(offset) + abs(error), .35)
            cue = when {
                !stalled -> null
                abs(offset) > .10 -> towards(game, normal * -offset)
                abs(error) > .035 -> GuidanceCue.Turn(sign(error))
                else -> null // The active observation will advance on the next passage.
            }
        } else {
            val next = routeStep(feet)
            progress(next.remaining, .45)
            cue = if (stalled) towards(game, next.target - feet) else null
        }
        return cue
    }

    private fun progress(remaining: Double, step: Double) {
        // Pacing over the same patch cannot postpone the hint. Once revealed, the trail
        // stays available until the next objective, so following it doesn't erase it.
        if (remaining < bestRemaining - step) {
            bestRemaining = remaining
            if (!stalled) elapsed = 0.0
        }
    }

    private fun towards(game: FourthwardGame, delta: Vec4): GuidanceCue? {
        if (abs(delta.dot(game.frame.normal)) > .11) {
            val target = atan2(delta.y, delta.x)
            return GuidanceCue.Turn(sign(Math.IEEEremainder(target - game.frame.angleRadians, PI)))
        }
        val projected = Vec3(delta.dot(game.frame.right), delta.z, delta.w)
        val length = projected.length()
        if (length < .06) return null
        val near = projected * (min(1.45, length) / length)
        val feet = game.frame.local(game.playerFootWorld())
        val head = game.trackedHead
        val solids = game.sections().filter { it.source.solid }
        val height = max(game.playerHeight, head.y - feet.y + game.playerHeadRadius)
        val eyeBase = head - Vec3(0.0, game.playerHeadRadius, 0.0)
        // Stop the strokes before a closed moving gate or a wall. No mutation or trial motion.
        for (scale in listOf(1.0, .65, .35)) {
            val step = near * scale
            if (solids.none {
                SliceGeometry.intersectsSweptCapsule(it, feet, feet + step, game.playerRadius, height) ||
                    SliceGeometry.intersectsSweptCapsule(it, eyeBase, eyeBase + step,
                        game.playerHeadRadius, game.playerHeadRadius * 2)
            }) return GuidanceCue.Walk(step)
        }
        return null
    }

    private data class Step(val target: Vec4, val remaining: Double)

    private fun routeStep(feet: Vec4): Step {
        var best = Double.POSITIVE_INFINITY
        var target = route.last()
        var remaining = 0.0
        var tail = 0.0
        // Prefer the outgoing segment when standing on a bend. Only cut the last few
        // centimetres of a corner, so a short route cannot point diagonally through a gate.
        for (i in route.lastIndex downTo 1) {
            val to = route[i]
            val leg = to - route[i - 1]
            val length = leg.length()
            if (length < .001) continue
            val along = ((feet - route[i - 1]).dot(leg) / (length * length)).coerceIn(0.0, 1.0)
            val onRoute = route[i - 1] + leg * along
            val away = (feet - onRoute).length()
            if (away < best - .08) {
                best = away
                target = if (away > .38) onRoute else to
                remaining = away + length * (1 - along) + tail
            }
            tail += length
        }
        return Step(target, remaining)
    }

    private fun routeFor(game: FourthwardGame, reached: Set<String>): List<Vec4> {
        val level = game.level
        val nodes = level.expedition?.checkpoints.orEmpty()
        val target = nodes.firstOrNull { it.id !in reached }?.volume?.center ?: level.goal.center
        val from = nodes.firstOrNull { it.id == reached.lastOrNull() }?.volume?.center ?: level.start
        fun p(x: Double, y: Double, depth: Double) = Vec4(x, y, 0.0, depth)
        // Bends follow the openings used by each level's authored solution. Straight-line
        // vectors to a checkpoint behind a partition would otherwise lead players into it.
        val bends = when (level.id) {
            "around" -> listOf(p(0.0, 1.2, 0.0), p(0.0, 1.2, -3.2), p(0.0, 0.0, -3.2))
            "crossed-portals", "motion-follow" -> listOf(p(target.x, target.y, from.w))
            "hidden-gallery" -> when (reached.size) {
                0 -> listOf(p(from.x, from.y, target.w))
                1 -> listOf(p(target.x, from.y, from.w))
                else -> emptyList()
            }
            "beacon-home" -> listOf(p(from.x, from.y, -.8), p(from.x, 0.0, -.8),
                p(target.x, 0.0, -.8), p(target.x, target.y, -.8))
            else -> emptyList()
        }
        return listOf(from) + bends + target
    }
}
