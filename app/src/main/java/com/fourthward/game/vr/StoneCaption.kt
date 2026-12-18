package com.fourthward.game.vr

import com.fourthward.game.core.Bay
import com.fourthward.game.core.FourthwardGame
import com.fourthward.game.core.StoneCourses
import com.fourthward.game.core.StoneWorld
import com.fourthward.game.core.StoneRun
import com.fourthward.game.core.Vec3
import kotlin.math.abs

/** Only short, unboxed lines. The whole floor stays visible when inspecting a junction. */
internal class StoneCaption {
    private var owner: StoneRun? = null
    private var previous: String? = null
    private var timeLeft = 0.0
    private var hintAtPushCount: Int? = null

    fun requestedHint(game: FourthwardGame): String? =
        previous.takeIf { owner === game.stoneRun && game.hintTier > 0 && !game.completed }

    fun update(game: FourthwardGame, dt: Double, visible: Boolean, viewForward: Vec3, controller: Boolean = false): String? {
        val run = game.stoneRun ?: return null
        if (!visible) return null
        val feet = game.playerFootWorld()
        val contact = run.feedback(feet)
        val message = when {
            game.completed -> "到达金旗  ·  ${run.course.title}"
            game.hintTier > 0 -> run.hint(game.hintTier, feet, game.frame, viewForward)?.let {
                if (game.hintTier == 3) "看脚边的光点。$it" else it
            }
            contact != null -> contact
            run.pushes == 0 && run.at(feet) == Bay() -> run.course.arrival
            run.course === StoneCourses.all.first() -> {
                val span = StoneWorld.SPAN
                val axis = game.frame.right
                val rotate = if (controller) "左右推右摇杆" else "左右横划右手"
                // Teach the operation in the room. Demonstrate the result only once the open
                // path really fits the player. Never draw a world-space solution marker.
                when {
                    run.slide != null -> "石头正在移开，留意它身后的通路。"
                    run.pushes > 0 -> when {
                        feet.y > span * .5 -> "沿侧廊回到刚才被石头挡住的路。"
                        feet.w > -span * 2.7 -> "路通了。沿原来的方向继续往前走。"
                        game.visibleSpheres().none { it.source.id=="goal" } -> "再转动切片，找通往金旗的路。"
                        else -> "走进金旗下的光圈。"
                    }
                    feet.y > span * .5 && feet.w < -span * 1.5 -> "朝金色双箭头走，就能推动石头。"
                    feet.y > span * .5 -> "沿侧廊绕到石头的另一面，找金色双箭头。"
                    // Crossing the nearest-cell boundary while walking in is not a missed turn.
                    // Keep the opening lesson stable until rotation guidance takes over.
                    feet.w > -span + .90 -> run.course.arrival
                    feet.w < -span - .90 -> "换个位置，再转动切片看看。"
                    abs(axis.y) < .5 || run.blocks(feet, feet + axis * ((span - feet.y) / axis.y),
                        game.playerRadius) -> "$rotate，转动切片观察两侧。"
                    else -> "侧廊出现了。沿青线绕到石头侧面。"
                }
            }
            else -> null
        }
        // Closing explicit advice at a new junction must not start a second instruction.
        // A successful push also resets the tier, but its outcome still needs feedback.
        val dismissed = owner === run && game.hintTier == 0 && hintAtPushCount == run.pushes && !game.completed
        hintAtPushCount = run.pushes.takeIf { game.hintTier > 0 }
        if (run !== owner || message != previous || dismissed) {
            timeLeft = when {
                dismissed -> 0.0
                game.hintTier > 0 -> 9.0
                else -> 6.0
            }
            owner = run
            previous = message
        }
        timeLeft -= dt.coerceIn(.0, .1)
        return message.takeIf { timeLeft > 0.0 }
    }
}
