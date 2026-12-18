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
    private var region: Region? = null
    private var lastMovement: Vec4? = null
    private var elapsed = 0.0
    private var sampleAge = 0.0
    private var idle = 0.0
    private var travel = 0.0
    private var bestRemaining = Double.POSITIVE_INFINITY
    private var cue: GuidanceCue? = null
    private var assistanceAge: Double? = null
    private val narratedTurns = mutableSetOf<String>()
    var rotationHintStarted = false; private set
    val reveal get() = ((assistanceAge ?: 0.0) / .75).coerceIn(0.0, 1.0)

    fun reset() { checkpointCount = -1 }

    fun update(game: FourthwardGame, dt: Double, active: Boolean): GuidanceCue? {
        rotationHintStarted = false
        if (game.completed) return null
        game.stoneRun?.let { run ->
            if (!active || game.hintTier != 3) {
                assistanceAge = null
                return null
            }
            val path = run.approach(game.playerFootWorld(), game.frame) ?: return null
            assistanceAge = (assistanceAge ?: .0) + dt
            if (path.angle != .0) return GuidanceCue.Turn(sign(path.angle))
            // Indicate just the next metre. On a push the trail ends before the stone face.
            val delta = Vec3(path.delta.dot(game.frame.right), .0, path.delta.w)
            val length = delta.length()
            val reach = if (path.pushing) length - StoneWorld.HALF else length
            if (reach < .04) return null
            return GuidanceCue.Walk(delta * (min(1.35, reach) / length))
        }
        val feet = game.playerFootWorld()
        val reached = game.completedCheckpointIds
        if (checkpointCount != reached.size || observation != game.observationStep) {
            checkpointCount = reached.size
            observation = game.observationStep
            route = routeFor(game, reached)
            bestRemaining = Double.POSITIVE_INFINITY
            beginRegion(feet)
        }
        if (!active) {
            // Do not interpret a pose change while a menu or tracking pause is active as pacing.
            lastMovement = null
            sampleAge = 0.0
            return null
        }
        assistanceAge = assistanceAge?.plus(dt)
        sampleAge += dt
        if (sampleAge < SAMPLE_SECONDS && lastMovement != null) return cue
        val sampledSeconds = sampleAge
        sampleAge = 0.0

        val currentRegion = checkNotNull(region)
        if (assistanceAge != null) {
            if (currentRegion.distanceOutside(feet) > ESCAPE_MARGIN) beginRegion(feet)
        } else {
            val expanded = currentRegion.including(feet)
            if (expanded.span > REGION_SPAN) beginRegion(feet) else region = expanded
        }

        val geometry = game.level.geometryTopic
        cue = if (geometry != null) {
            val degrees = GeometryExhibits.observations(geometry)[observation].angleDegrees
            val error = Math.IEEEremainder(Math.toRadians(degrees) - game.frame.angleRadians, 2 * PI)
            trackWandering(feet, sampledSeconds, abs(error), Math.toRadians(12.0))
            if (assistanceAge != null && abs(error) > Math.toRadians(5.0)) GuidanceCue.Turn(sign(error)) else null
        } else {
            val next = routeStep(feet)
            trackWandering(feet, sampledSeconds, next.remaining, .45)
            if (assistanceAge != null) towards(game, next.target - feet) else null
        }
        // Keep the visual arc available on every visit, but never nag after a retry or detour.
        rotationHintStarted = cue is GuidanceCue.Turn && narratedTurns.add(game.level.id)
        return cue
    }

    private fun beginRegion(feet: Vec4) {
        region = Region(feet)
        lastMovement = feet
        elapsed = 0.0
        idle = 0.0
        travel = 0.0
        cue = null
        assistanceAge = null
    }

    private fun trackWandering(feet: Vec4, dt: Double, remaining: Double, progressStep: Double) {
        if (remaining < bestRemaining - progressStep) {
            bestRemaining = remaining
            if (assistanceAge == null) beginRegion(feet)
        }
        if (assistanceAge != null) return

        val distance = (feet - (lastMovement ?: feet)).length()
        if (distance >= .04) {
            travel += distance
            lastMovement = feet
            idle = 0.0
        } else {
            if (lastMovement == null) lastMovement = feet
            idle += dt
        }
        if (idle > IDLE_RESET_SECONDS) {
            beginRegion(feet)
            return
        }
        if (travel > 0 && idle < IDLE_GRACE_SECONDS) elapsed += dt

        val local = checkNotNull(region)
        val revisitedDistance = travel - (feet - local.start).length()
        if (elapsed >= WANDER_SECONDS - 1e-6 && local.span >= .45 && revisitedDistance >= 1.25) {
            assistanceAge = dt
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
        val solids = game.renderSections().filter { it.source.solid }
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

    /** Bounds remain fixed while a hint is visible so walking out clears it. */
    private data class Region(val start: Vec4, val low: Vec4 = start, val high: Vec4 = start) {
        val span get() = (high - low).length()

        fun including(feet: Vec4) = copy(
            low = Vec4(min(low.x, feet.x), min(low.y, feet.y), min(low.z, feet.z), min(low.w, feet.w)),
            high = Vec4(max(high.x, feet.x), max(high.y, feet.y), max(high.z, feet.z), max(high.w, feet.w)),
        )

        fun distanceOutside(feet: Vec4): Double {
            val nearest = Vec4(feet.x.coerceIn(low.x, high.x), feet.y.coerceIn(low.y, high.y),
                feet.z.coerceIn(low.z, high.z), feet.w.coerceIn(low.w, high.w))
            return (feet - nearest).length()
        }
    }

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
            "crossed-portals" -> listOf(p(target.x, target.y, from.w))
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

    private companion object {
        const val SAMPLE_SECONDS = .20
        const val WANDER_SECONDS = 45.0
        const val REGION_SPAN = 3.2
        const val ESCAPE_MARGIN = .65
        const val IDLE_GRACE_SECONDS = 2.0
        const val IDLE_RESET_SECONDS = 8.0
    }
}
