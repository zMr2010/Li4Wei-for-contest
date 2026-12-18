package com.fourthward.game.vr

import com.fourthward.game.core.FourthwardGame
import com.fourthward.game.core.Vec3
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sign

/** One reachable action at a time. Distances are in the actual slice, never headset coordinates. */
internal object MovementGuide {
    enum class Stage(val label: String) {
        CLEAR("避开墙面"), CENTER("回到中线"), PASS("绕过这面墙"), RETURN("靠近绿旗"), FLAG("找找旗帜")
    }

    data class Step(val stage: Stage, val turn: Double = 0.0, val side: Double = 0.0, val depth: Double = 0.0) {
        fun text(forward: Vec3, angle: Double): String {
            if (turn != 0.0) {
                val degrees = ((Math.toDegrees(angle + turn).roundToInt() % 360) + 360) % 360
                val direction = if (turn > 0) "向右" else "向左"
                return "${stage.label} · 把切片${direction}转到 $degrees°"
            }
            val distance = hypot(side, depth)
            val along = side * forward.x + depth * forward.z
            val across = -side * forward.z + depth * forward.x
            val bearing = Math.toDegrees(atan2(across, along))
            val direction = when {
                abs(bearing) > 150 -> return "${stage.label} · 先转身看看"
                abs(bearing) > 105 -> return "${stage.label} · 先向${if (bearing > 0) "右" else "左"}转头看看"
                abs(bearing) < 16 -> "前"
                abs(bearing) < 74 -> if (bearing > 0) "右前" else "左前"
                else -> if (bearing > 0) "右" else "左"
            }
            // Keep short steps precise enough to clear the wall without changing at every frame.
            val tenths = if (distance < 1.5) (distance * 5).roundToInt() * 2 else (distance * 2).roundToInt() * 5
            val fraction = if (tenths % 10 == 0) "" else ".${tenths % 10}"
            val amount = if (tenths < 3) "一小步" else "约 ${tenths / 10}$fraction 米"
            return "${stage.label} · 向${direction}走$amount"
        }
    }

    fun next(game: FourthwardGame): Step? {
        if (game.completed) return null
        val feet = game.playerFootWorld()
        val delta = game.level.goal.center - feet
        val frame = game.frame
        // Either direction of a plane works. Keep the sign of the player's chosen side.
        fun align(stage: Stage, target: Double): Step? {
            val angle = Math.IEEEremainder(target - frame.angleRadians, PI)
            return if (abs(angle) > Math.toRadians(3.0)) Step(stage, turn = angle) else null
        }
        if (game.level.id == "around") {
            val front = game.level.world.boxes.first { it.id == "tutorial-wall" }
            val right = game.level.world.boxes.first { it.id == "tutorial-wall-right" }
            val back = game.level.world.boxes.first { it.id == "tutorial-wall-back" }
            val margin = game.playerRadius + .06
            val inside = abs(feet.x) < right.center.x - right.halfExtents.x - margin &&
                feet.w < front.center.w - front.halfExtents.w - margin &&
                feet.w > back.center.w + back.halfExtents.w + margin
            if (!inside) {
                // The excursion into Y must clear the entire body, even at a side or rear wall.
                if (abs(feet.y) < front.halfExtents.y + margin + .09) {
                    align(Stage.CLEAR, PI / 2)?.let { return it }
                    val way = if (abs(feet.y) < .05) sign(frame.right.y) else sign(feet.y)
                    return Step(Stage.CLEAR, side = (way * 1.2 - feet.y) / frame.right.y)
                }
                if (abs(feet.x) > .16) {
                    align(Stage.CENTER, 0.0)?.let { return it }
                    return Step(Stage.CENTER, side = -feet.x / frame.right.x)
                }
                return Step(Stage.PASS, depth = delta.w)
            }
        }
        // No walls along this leg. Instead of assuming a 90° slice, use the line from the
        // current position to the flag. It also works after walking before the first turn.
        val stage = if (game.level.id == "around" && abs(feet.y) > .4) Stage.RETURN else Stage.FLAG
        if (abs(delta.dot(frame.normal)) > .15) {
            val desired = atan2(delta.y, delta.x)
            val turn = Math.IEEEremainder(desired - frame.angleRadians, PI)
            return Step(stage, turn = turn)
        }
        return Step(stage, side = delta.dot(frame.right), depth = delta.w)
    }
}
