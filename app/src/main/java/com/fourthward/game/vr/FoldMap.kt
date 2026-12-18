package com.fourthward.game.vr

import com.fourthward.game.core.FoldPoint
import com.fourthward.game.core.FoldWorld
import com.fourthward.game.core.FourthwardGame
import com.fourthward.game.core.Vec3
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt

/**
 * Two architectural plans of the room the player occupies. A plan contains exactly
 * one layer. It never joins rooms sharing a projected location on different layers.
 * This value is an atlas key, so only visible changes should invalidate it.
 */
data class FoldMap(
    val title: String,
    val angle: Int,
    val xw: Layer,
    val yw: Layer,
    val lamps: String,
    val target: String,
    val compact: Boolean = false,
    /** Stone galleries use the track and block legend even when both slices are empty. */
    val stone: Boolean = false,
) : InLevelMap {
    /** Keep both projections in place while hiding the footer duplicated on the task card. */
    override val visibleHeightDp get() = if (compact) 328 else HEIGHT_DP

    data class Point(val x: Float, val y: Float)

    /** A null bearing means that the gaze has no direction in this projection. */
    data class Marker(val point: Point, val bearing: Int?)

    data class Room(
        val id: String,
        val point: Point,
        val station: String?,
        val start: Boolean,
        val exit: Boolean,
        val crossLayer: Boolean,
        val occupied: Boolean,
    ) {
        /** Move the label to the far side of the tile as the player approaches its centre. */
        fun labelOffset(player: Point): Float {
            if (!occupied || abs(point.x - player.x) > 17f || abs(point.y - player.y) > 14f) return 0f
            return if (player.y < point.y) 13f else -13f
        }
    }

    enum class Gate { NONE, CLOSED, OPEN }
    data class Passage(val a: String, val b: String, val gate: Gate, val rail: Boolean = false)
    data class Block(val number: Int, val point: Point, val moving: Boolean)
    data class Layer(
        val yAxis: Boolean,
        val fixed: Int,
        val current: Boolean,
        val rooms: Map<String, Room>,
        val passages: List<Passage>,
        val player: Marker,
        val blocks: List<Block> = emptyList(),
    )

    companion object {
        const val WIDTH_DP = 600
        const val HEIGHT_DP = 400

        /** Map axes stay fixed when the player turns. Rotate the marker, never the paper. */
        internal fun marker(origin: Point, side: Double, depth: Double, step: Float,
                            view: Vec3, horizontal: Double): Marker {
            fun pixel(v: Double) = (v * 2).roundToInt() * .5f
            val point = Point(pixel(origin.x + side * step), pixel(origin.y + depth * step))
            val dx = view.x * horizontal
            val heading = if (dx * dx + view.z * view.z > .0001)
                (atan2(dx, -view.z) * 180.0 / PI).roundToInt().mod(360) else null
            return Marker(point, heading)
        }

        /** viewForward is the gaze vector in gameplay space, prior to lifting it into 4D. */
        fun from(game: FourthwardGame, viewForward: Vec3, levelCode: String = "", compact: Boolean = false): FoldMap? {
            val run = game.foldRun ?: return null
            val puzzle = run.puzzle
            val cell = puzzle.nodes.getValue(run.at)
            val offset = (game.playerFootWorld() - FoldWorld.center(puzzle, run.at)) * (1.0 / FoldWorld.SPACING)
            val angle = game.rotationDegrees.roundToInt() % 360
            val span = puzzle.nodes.values
            val top = span.minOf { it.w }
            val bottom = span.maxOf { it.w }
            // Keep W registered across both plans even if one of them shows only a corridor.
            val step = minOf(58f, 235f / (bottom - top + 1), 264f / maxOf(
                span.maxOf { it.x } - span.minOf { it.x } + 1,
                span.maxOf { it.y } - span.minOf { it.y } + 1,
            ))
            val midW = (top + bottom) * .5f

            fun layer(yAxis: Boolean): Layer {
                fun fixed(p: FoldPoint) = if (yAxis) p.x else p.y
                fun side(p: FoldPoint) = if (yAxis) p.y else p.x
                val fixedCoord = fixed(cell)
                val nodes = puzzle.nodes.filterValues { fixed(it) == fixedCoord }
                val mid = (nodes.values.minOf(::side) + nodes.values.maxOf(::side)) * .5f
                val centre = if (yAxis) 447f else 153f
                fun point(p: FoldPoint) = Point(centre + (side(p) - mid) * step, 199f + (p.w - midW) * step)

                val passages = mutableListOf<Passage>()
                val crossings = mutableSetOf<String>()
                for ((a, b, rule) in puzzle.paths) {
                    when {
                        a in nodes && b in nodes -> passages += Passage(a, b, when {
                            rule.isEmpty() -> Gate.NONE
                            run.matches(rule) -> Gate.OPEN
                            else -> Gate.CLOSED
                        })
                        a in nodes -> crossings += a
                        b in nodes -> crossings += b
                    }
                }
                val rooms = nodes.mapValues { (id, p) ->
                    val port = puzzle.ports[id]?.let { if (yAxis) it.second else it.first }
                    Room(id, point(p), port, id == puzzle.start, id == puzzle.exit,
                        id in crossings, id == run.at)
                }

                val player = marker(point(cell), if (yAxis) offset.y else offset.x, offset.w, step,
                    viewForward, if (yAxis) game.frame.right.y else game.frame.right.x)
                return Layer(yAxis, fixedCoord, angle % 180 == (if (yAxis) 90 else 0),
                    rooms, passages, player)
            }
            val lamps = buildString {
                puzzle.circuits.forEach { append(if (run.lit(it)) it else it.lowercaseChar()) }
            }
            val title = if (levelCode.isBlank()) puzzle.title else "$levelCode  ${puzzle.title}"
            return FoldMap(title, angle, layer(false), layer(true), lamps, puzzle.target, compact)
        }
    }
}
