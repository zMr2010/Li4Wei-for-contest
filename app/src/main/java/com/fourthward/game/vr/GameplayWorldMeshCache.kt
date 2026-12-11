package com.fourthward.game.vr

import com.fourthward.game.core.FourthwardGame
import com.fourthward.game.core.SliceFrame
import com.fourthward.game.core.TutorialLevel
import com.fourthward.game.core.Vec3
import com.fourthward.game.core.World4
import kotlin.math.abs

/** Tracks the slice in which the native renderer's current world mesh was authored. */
internal class GameplayWorldMeshCache {
    data class Update(val mesh: VrSceneBuilder.WorldMesh?, val translation: Vec3)

    private class AuthoredWorld(
        val frame: SliceFrame,
        val world: World4,
        val level: TutorialLevel,
        val completed: Boolean,
        val goalReady: Boolean,
        val checkpoints: Set<String>,
    )

    private var authored: AuthoredWorld? = null

    fun clear() { authored = null }

    fun update(game: FourthwardGame): Update {
        val frame = game.frame
        val world = game.world
        val level = game.level
        val completed = game.completed
        val goalReady = game.goalReady
        val checkpoints = game.completedCheckpointIds
        val previous = authored
        if (previous != null && previous.world === world && previous.level === level &&
            previous.completed == completed && previous.goalReady == goalReady && previous.checkpoints == checkpoints) {
            translationFrom(previous.frame, frame, world)?.let { return Update(null, it) }
        }

        val mesh = VrSceneBuilder.buildWorld(game)
        authored = AuthoredWorld(frame, world, level, completed, goalReady, checkpoints)
        return Update(mesh, Vec3.ZERO)
    }

    companion object {
        // Periodically recenter the float vertex buffer to preserve precision during long walks.
        private const val MAX_TRANSLATION_METERS = 4.0

        internal fun translationFrom(authored: SliceFrame, current: SliceFrame, world: World4): Vec3? {
            if (current.angleRadians != authored.angleRadians) return null
            if (current.origin == authored.origin) return Vec3.ZERO

            val translation = current.local(authored.origin)
            if (!(translation.lengthSquared() <= MAX_TRANSLATION_METERS * MAX_TRANSLATION_METERS)) return null

            // Bounds only the rounding of the meter coordinates and of the two dot-product
            // terms. A physical displacement along the fourth axis changes the slice.
            val dx = (authored.origin.x - current.origin.x) * current.normal.x
            val dy = (authored.origin.y - current.origin.y) * current.normal.y
            val xError = (Math.ulp(authored.origin.x) + Math.ulp(current.origin.x)) * abs(current.normal.x)
            val yError = (Math.ulp(authored.origin.y) + Math.ulp(current.origin.y)) * abs(current.normal.y)
            val roundingBound = 4.0 * (xError + yError + Math.ulp(dx) + Math.ulp(dy))
            if (!(abs(dx + dy) <= roundingBound)) return null

            // A sphere just grazing the slice can switch from absent to tiny. That also
            // controls its attached landmark, which does not shrink to a tangent point.
            for (sphere in world.spheres) {
                val before = authored.signedDistance(sphere.center)
                val after = current.signedDistance(sphere.center)
                val radiusSquared = sphere.radius * sphere.radius
                if ((before * before < radiusSquared) != (after * after < radiusSquared)) return null
            }
            return translation
        }
    }
}
