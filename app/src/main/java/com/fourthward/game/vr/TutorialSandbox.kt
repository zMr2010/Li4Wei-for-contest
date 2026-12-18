package com.fourthward.game.vr

import com.fourthward.game.core.LessonLoop
import com.fourthward.game.core.LessonTutorials
import com.fourthward.game.core.Vec3

/** A silent tabletop demonstration stored at a single pose in tracking space. */
internal class TutorialSandbox private constructor(
    private val player: LessonLoop,
    anchor: VrPose,
    private val flagColorArgb: Int,
) {
    var anchor = anchor
        private set
    private var mesh: FloatArray? = null

    fun reanchor(head: VrTrackingMath.Pose) {
        anchor = placement(head)
        mesh = null
    }

    fun tick(deltaSeconds: Double, active: Boolean): Boolean {
        if (!player.tick(deltaSeconds, active)) return false
        mesh = null
        return true
    }

    fun vertices(): FloatArray = mesh ?: LessonSceneBuilder.build(player.scene, anchor, flagColorArgb)
        .also { mesh = it }

    companion object {
        fun supports(levelIndex: Int): Boolean = levelIndex in 0..5

        fun open(levelIndex: Int, head: VrTrackingMath.Pose, flagColorArgb: Int = 0xFF67E8DB.toInt()): TutorialSandbox? {
            if (!supports(levelIndex)) return null
            return TutorialSandbox(LessonLoop(LessonTutorials.lesson(levelIndex)), placement(head), flagColorArgb)
        }

        private fun placement(head: VrTrackingMath.Pose): VrPose {
            val right = VrTrackingMath.horizontalRight(head) ?: Vec3(1.0, 0.0, 0.0)
            val normal = Vec3(-right.z, 0.0, right.x)
            val position = (head.position - normal * 1.25).copy(y = (head.position.y - .23).coerceAtLeast(.65))
            return VrPose(position, right, Vec3(0.0, 1.0, 0.0), normal)
        }
    }
}
