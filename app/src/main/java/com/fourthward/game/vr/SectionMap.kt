package com.fourthward.game.vr

import com.fourthward.game.core.FourthwardGame
import com.fourthward.game.core.GeometryExhibits
import com.fourthward.game.core.GeometryTopic
import com.fourthward.game.core.TutorialLevel
import kotlin.math.roundToInt

/** A single reading surface. Only levels with an actual map opt in, including future stone courses. */
sealed interface InLevelMap {
    val visibleHeightDp: Int get() = FoldMap.HEIGHT_DP
}

internal val TutorialLevel.hasMap: Boolean
    get() = geometryTopic != null || fold != null || stone != null

/** Stationary exhibits have no walkable route. Plot the live section and the observation sequence.
 * Quantize to display pixels so tracking noise cannot continuously invalidate the map atlas. */
internal data class SectionMap(
    val title: String,
    val angle: Int,
    val targets: List<Int>,
    val observed: Int,
    val shapes: List<Shape>,
) : InLevelMap {
    data class Shape(val x: Int, val y: Int, val width: Int, val height: Int, val round: Boolean)

    companion object {
        private const val SCALE = 75
        private fun pixels(meters: Double) = (meters * SCALE).roundToInt()

        fun from(game: FourthwardGame, code: String): SectionMap {
            val topic = requireNotNull(game.level.geometryTopic)
            val frame = game.frame
            val eye = frame.local(game.level.start)
            val shapes = if (topic == GeometryTopic.HYPERSPHERE) {
                game.visibleSpheres().map {
                    val diameter = pixels(2 * it.radius)
                    Shape(pixels(it.center.x - eye.x), 0, diameter, diameter, true)
                }
            } else game.renderSections().map {
                val min = it.vertices.minOf { v -> v.x }
                val max = it.vertices.maxOf { v -> v.x }
                val y = if (topic == GeometryTopic.AMBIGUOUS_SECTION) 1.45 - it.source.center.z else 0.0
                Shape(pixels((min + max) / 2 - eye.x), pixels(y), pixels(max - min),
                    pixels(2 * it.source.halfExtents.z), false)
            }
            return SectionMap("$code  ${game.level.title}", game.rotationDegrees.roundToInt().mod(360),
                GeometryExhibits.observations(topic).map { it.angleDegrees.toInt() }, game.observationStep, shapes)
        }
    }
}
