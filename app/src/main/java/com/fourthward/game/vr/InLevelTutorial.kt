package com.fourthward.game.vr

import com.fourthward.game.core.Box4
import com.fourthward.game.core.FourthwardGame
import com.fourthward.game.core.GeometryExhibits
import com.fourthward.game.core.HandLandmarks
import com.fourthward.game.core.HandPanelGesture
import com.fourthward.game.core.HandPanelGestureConfig
import com.fourthward.game.core.HandSurface
import com.fourthward.game.core.SliceGeometry
import com.fourthward.game.core.SphereSection
import com.fourthward.game.core.Vec3
import com.fourthward.game.core.Vec4
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min

internal enum class TutorialCue(val clip: String, val text: String) {
    FLAG("guide_walk_flag", "你面前的就是我们要找的目标。直接走过去，或者用手把它拉过来。手向前抓握，然后收回，就是拉的动作。"),
    SEARCH("guide_turn_search", "看不见旗子了吧？我教你怎么四维旋转。掌心向前，手臂向前直伸，尝试左右移动你的手。"),
    PALM("guide_turn_palm", "你的掌心方向不对，是向前。"),
    OVERSHOT("guide_turn_overshot", "转过头了，往回转一点。"),
    APPROACH("guide_turn_approach", "对，走过去就可以了。"),
    WALL("guide_wall_front", "这么高的墙，两边走走看看能不能过去。"),
    BOX("guide_wall_side", "坏了……这下旗子好像是在这个大盒子里面。"),
    ROTATION("guide_wall_rotate", "对，看来你掌握得很不错。"),
    SHOW("guide_wall_sandbox", "你可以看看视线下方的教程，这也许对你有帮助。"),
    THROUGH("guide_wall_flag", "完美，你看来已经熟练掌握了如何探索四维空间。我们就靠你了！"),
    SPHERE("guide_sphere_start", "看看眼前的小球。转到四十五度，看看它会变多大，再转到一百三十五度，观察它什么时候消失。"),
    CUBE("guide_cube_start", "先看眼前的正方形截面，再转到四十五度和九十度。留意宽度怎么变，哪些边长一直没变。"),
    COMPARE("guide_compare_start", "看看上下两个物体，现在它们的截面一样。分别转到四十五度和九十度，比较它们沿哪个方向变长或变短。"),
    STAY("guide_observe_stay", "找到了。保持这个角度，仔细看一会儿。"),
    STALLED_ROTATE("guidance_rotate", "试着转动一下切面，看看另一边。"),
}

/** Uses the actual slice, view cone and solid walls. Head direction is the gaze proxy. */
internal object TutorialVisibility {
    fun flagInView(game: FourthwardGame, forward: Vec3, goal: SphereSection): Boolean {
        if (goal.radius < .085) return false
        val banner = Vec3(goal.center.x + .16, -game.frame.origin.z + 1.0, goal.center.z)
        val toward = banner - game.trackedHead
        val distance = toward.length()
        if (distance < 1e-5 || toward.dot(forward) < distance * .78) return false
        val eye = game.playerWorld()
        val target = game.frame.world(banner)
        return game.world.boxes.none { it.solid && intersection(it, eye, target) != null }
    }

    fun wallInView(game: FourthwardGame, forward: Vec3): String? {
        val eye = game.playerWorld()
        val target = game.frame.world(game.trackedHead + forward * 6.0)
        return game.world.boxes.asSequence().filter { it.solid }
            .mapNotNull { box -> intersection(box, eye, target)?.let { it to box.id } }
            .minByOrNull { it.first }?.second
    }

    private fun intersection(box: Box4, start: Vec4, end: Vec4): Double? {
        val offset = start - box.center
        val delta = end - start
        var enter = .0001
        var exit = .9999
        for (index in box.basis.indices) {
            val axis = box.basis[index]
            val startOnAxis = offset.dot(axis)
            val stepOnAxis = delta.dot(axis)
            val extent = box.halfExtents[index]
            if (abs(stepOnAxis) < 1e-9) {
                if (abs(startOnAxis) > extent) return null
                continue
            }
            val a = (-extent - startOnAxis) / stepOnAxis
            val b = (extent - startOnAxis) / stepOnAxis
            enter = maxOf(enter, minOf(a, b))
            exit = minOf(exit, maxOf(a, b))
            if (enter > exit) return null
        }
        return enter
    }
}

/** One-shot cues are evaluated against current play so a delayed clip cannot give old directions. */
internal class InLevelTutorial(private val game: FourthwardGame) {
    private val spoken = mutableSetOf<TutorialCue>()
    private var time = 0.0
    private var lastProgress = 0.0
    private var bestDistance = Double.POSITIVE_INFINITY
    private var bestAngleError = Double.POSITIVE_INFINITY
    private var observed = 0
    private var everSawFlag = false
    private var heldFlag = 0.0
    private var overshotUntil = 0.0
    private var overshotDirection = 0.0
    private var latestRotation = Double.NEGATIVE_INFINITY
    private var lastTurn = 0.0
    private var rotationTravel = 0.0
    private var searchHeading: Vec3? = null
    private var lookedAround = false
    private var previousFeet: Vec4? = null
    private var wallFirstSeen: Double? = null
    private var seenAnotherWall = false
    private var wallCandidate: String? = null
    private var wallLookTime = 0.0
    private val palm = HandPanelGesture(HandPanelGestureConfig(facingSurface = HandSurface.BACK))
    private var previousWrongPalm: Vec3? = null
    private var badSwipeTravel = 0.0
    private var badSwipeTime = 0.0

    val needsAttention: Boolean get() = time - lastProgress >= 60.0
    fun viewedSandbox() { lastProgress = time }
    fun finish(): Boolean = rotationTravel >= .035 && spoken.add(TutorialCue.THROUGH)

    fun interruptTracking() {
        searchHeading = null
        previousFeet = null
        heldFlag = 0.0
        wallCandidate = null
        wallLookTime = 0.0
        palm.reset()
        clearPalmSample()
    }

    fun update(dt: Double, localForward: Vec3, head: VrTrackingMath.Pose, right: HandLandmarks?,
               rotatedRadians: Double, canSpeak: Boolean): TutorialCue? {
        time += dt
        val turned = abs(rotatedRadians)
        if (turned > .00001) {
            latestRotation = time
            lastTurn = rotatedRadians
            if (overshotDirection * lastTurn < 0.0) overshotUntil = 0.0
        }
        val usedRotation = rotationTravel >= .035
        rotationTravel += turned
        if (!usedRotation && rotationTravel >= .035) lastProgress = time

        val foot = game.playerFootWorld()
        val distance = (game.level.goal.center - foot).length()
        val approach = (previousFeet?.let { (game.level.goal.center - it).length() } ?: distance) - distance
        previousFeet = foot
        if (distance < bestDistance - .22) {
            bestDistance = distance
            lastProgress = time
        }
        if (observed != game.observationStep) {
            observed = game.observationStep
            bestAngleError = Double.POSITIVE_INFINITY
            lastProgress = time
        }

        val horizontal = localForward.copy(y = 0.0)
        val length = horizontal.length()
        if (length > .3) {
            val direction = horizontal * (1.0 / length)
            val firstHeading = searchHeading ?: direction.also { searchHeading = it }
            if (firstHeading.dot(direction) <= cos(.48)) lookedAround = true
        }
        val cue = when (game.level.id) {
            "walk", "turn", "around" -> movementCue(dt, localForward, head, right, approach)
            else -> observationCue()
        }
        return cue?.takeIf { canSpeak && spoken.add(it) }
    }

    private fun movementCue(dt: Double, forward: Vec3, head: VrTrackingMath.Pose,
                            right: HandLandmarks?, approach: Double): TutorialCue? {
        val goal = SliceGeometry.sliceSphere(game.level.goal, game.frame)
        val visible = goal != null && TutorialVisibility.flagInView(game, forward, goal)
        val previousHold = heldFlag
        heldFlag = if (visible) heldFlag + dt else 0.0
        if (heldFlag >= .20 && !everSawFlag) {
            everSawFlag = true
            lastProgress = time
        }
        // A head turn can lose sight of a flag without the player overshooting the slice.
        if (visible) overshotUntil = 0.0
        if (!visible && previousHold in .075.. .85 && time - latestRotation < .20 &&
            (goal == null || goal.radius < .085)) {
            overshotDirection = lastTurn
            overshotUntil = time + 9.0
        }

        return when (game.level.id) {
            "walk" -> TutorialCue.FLAG.takeIf { heldFlag >= .23 }
            "turn" -> turnCue(dt, head, right, visible, approach)
            else -> wallCue(dt, forward)
        }
    }

    private fun turnCue(dt: Double, head: VrTrackingMath.Pose, right: HandLandmarks?,
                        visible: Boolean, approach: Double): TutorialCue? {
        if (visible && TutorialCue.APPROACH !in spoken &&
            (heldFlag >= .85 && time - latestRotation > .25 || heldFlag >= .22 && approach > .002)) {
            return TutorialCue.APPROACH
        }
        if (!visible && time < overshotUntil && TutorialCue.OVERSHOT !in spoken) return TutorialCue.OVERSHOT
        if (wrongPalm(dt, head, right) && TutorialCue.PALM !in spoken) return TutorialCue.PALM
        return TutorialCue.SEARCH.takeIf {
            !visible && !everSawFlag && rotationTravel < .50 && time >= 1.0 && lookedAround
        }
    }

    private fun wrongPalm(dt: Double, head: VrTrackingMath.Pose, right: HandLandmarks?): Boolean {
        if (TutorialCue.SEARCH !in spoken || TutorialCue.APPROACH in spoken || right == null ||
            time - latestRotation < .5) {
            clearPalmSample()
            return false
        }
        val state = palm.update(right, head.position, dt)
        val ahead = right.palm - head.position
        if (!state.validTracking || !state.isOpen || state.facingDot >= .50 ||
            ahead.dot(head.normal * -1.0) < .23) {
            clearPalmSample()
            return false
        }
        val previous = previousWrongPalm
        previousWrongPalm = ahead
        if (previous == null) return false
        val step = ahead - previous
        val lateral = abs(step.dot(head.right))
        if (step.length() < .12 && lateral >= .001 && lateral > abs(step.y) * 1.6 &&
            lateral > abs(step.dot(head.normal)) * 1.6) {
            badSwipeTravel += lateral
            badSwipeTime = .45
        } else badSwipeTime -= dt
        if (badSwipeTime <= 0.0) badSwipeTravel = 0.0
        return badSwipeTravel >= .11
    }

    private fun clearPalmSample() {
        previousWrongPalm = null
        badSwipeTravel = 0.0
        badSwipeTime = 0.0
    }

    private fun wallCue(dt: Double, forward: Vec3): TutorialCue? {
        val wall = TutorialVisibility.wallInView(game, forward)
        if (wallCandidate != wall) {
            wallCandidate = wall
            wallLookTime = 0.0
        }
        wallLookTime += dt
        if (wall == "tutorial-wall" && wallLookTime >= .3 && wallFirstSeen == null) {
            wallFirstSeen = time
            lastProgress = time
        }
        if (wallFirstSeen != null && !seenAnotherWall && wall in SIDE_WALLS && wallLookTime >= .36) {
            seenAnotherWall = true
            lastProgress = time
        }
        val rotated = rotationTravel >= .035
        return when {
            rotated && heldFlag >= .35 && TutorialCue.THROUGH !in spoken -> TutorialCue.THROUGH
            rotated && TutorialCue.ROTATION !in spoken -> TutorialCue.ROTATION
            !rotated && wallFirstSeen != null && TutorialCue.WALL !in spoken -> TutorialCue.WALL
            !rotated && seenAnotherWall && TutorialCue.BOX !in spoken -> TutorialCue.BOX
            !rotated && wallFirstSeen?.let { time - it >= 20.0 } == true -> TutorialCue.SHOW
            else -> null
        }
    }

    private fun observationCue(): TutorialCue? {
        val topic = game.level.geometryTopic ?: return null
        val target = GeometryExhibits.observations(topic).getOrNull(observed)?.angleDegrees ?: return null
        val distance = abs(target - game.rotationDegrees)
        val error = min(distance, 360.0 - distance)
        if (error < bestAngleError - 4.0) {
            bestAngleError = error
            lastProgress = time
        }
        val intro = when (game.level.id) {
            "hypersphere" -> TutorialCue.SPHERE
            "tesseract" -> TutorialCue.CUBE
            else -> TutorialCue.COMPARE
        }
        return when {
            intro !in spoken -> intro
            observed > 0 && error <= 6.0 -> TutorialCue.STAY
            else -> null
        }
    }

    private companion object {
        val SIDE_WALLS = setOf("tutorial-wall-left", "tutorial-wall-right", "tutorial-wall-back")
    }
}
