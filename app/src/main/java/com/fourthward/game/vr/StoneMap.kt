package com.fourthward.game.vr

import com.fourthward.game.core.Bay
import com.fourthward.game.core.FourthwardGame
import com.fourthward.game.core.StoneWorld
import com.fourthward.game.core.Vec3
import kotlin.math.roundToInt

/** Two floor plans through the current bay. Use the walk graph, never a solution path.
 * A link out of the fixed layer is a port, not a corridor to a projected neighbour. */
internal object StoneMap {
    fun from(game: FourthwardGame, view: Vec3, levelCode: String): FoldMap {
        val run = checkNotNull(game.stoneRun)
        val course = run.course
        val feet = game.playerFootWorld()
        val here = run.at(feet)
        val offset = (feet - here.center) * (1.0 / StoneWorld.SPAN)
        val angle = game.rotationDegrees.roundToInt().mod(360)
        val bays = course.bays
        val top = bays.maxOf { it.forward }
        val bottom = bays.minOf { it.forward }
        val middle = (top + bottom) * .5f
        // Stable scale in both drawings and while passing through a cross-layer doorway.
        val columns = maxOf(bays.maxOf { it.x } - bays.minOf { it.x }, bays.maxOf { it.y } - bays.minOf { it.y }) + 1
        val step = minOf(58f, 235f / (top - bottom + 1), 264f / columns)
        fun id(bay: Bay) = "${bay.x},${bay.y},${bay.forward}"

        fun layer(yAxis: Boolean): FoldMap.Layer {
            fun fixed(b: Bay) = if (yAxis) b.x else b.y
            fun side(b: Bay) = if (yAxis) b.y else b.x
            val coordinate = fixed(here)
            val nodes = bays.filter { fixed(it) == coordinate }
            val center = if (yAxis) 447f else 153f
            val mid = (nodes.minOf(::side) + nodes.maxOf(::side)) * .5f
            fun point(b: Bay) = FoldMap.Point(center + (side(b) - mid) * step, 199f + (middle - b.forward) * step)
            val links = mutableListOf<FoldMap.Passage>()
            val rooms = nodes.associate { b ->
                var port = false
                for (direction in course.edges(b)) {
                    val other = b + direction
                    if (fixed(other) != coordinate) port = true
                    // Undirected edges are emitted exactly once, even for a reverse-only push.
                    else if (side(other) > side(b) || other.forward > b.forward) {
                        links += FoldMap.Passage(id(b), id(other), FoldMap.Gate.NONE, course.onRail(b, direction))
                    }
                }
                val key = id(b)
                key to FoldMap.Room(key, point(b), null, b == Bay(), b == course.exit, port, b == here)
            }
            val blocks = run.stones.mapIndexedNotNull { index, bay ->
                val slide = run.slide?.takeIf { it.index == index }
                // On a transverse push change layers once, at the midpoint. On a
                // longitudinal push use the same eased centre as the rendered block.
                val at = if (slide != null && slide.progress >= .5) slide.destination else bay
                if (fixed(at) != coordinate) return@mapIndexedNotNull null
                val position = if (slide == null) point(bay) else {
                    val delta = (slide.center - bay.center) * (1.0 / StoneWorld.SPAN)
                    val origin = point(bay)
                    FoldMap.Point(origin.x + (if (yAxis) delta.y else delta.x).toFloat() * step,
                        origin.y + delta.w.toFloat() * step)
                }
                FoldMap.Block(index + 1, position, slide != null)
            }
            val player = FoldMap.marker(point(here), if (yAxis) offset.y else offset.x, offset.w, step,
                view, if (yAxis) game.frame.right.y else game.frame.right.x)
            return FoldMap.Layer(yAxis, coordinate, angle % 180 == (if (yAxis) 90 else 0),
                rooms, links, player, blocks)
        }

        return FoldMap("$levelCode  ${course.title}", angle, layer(false), layer(true),
            lamps = "", target = "", stone = true)
    }
}
