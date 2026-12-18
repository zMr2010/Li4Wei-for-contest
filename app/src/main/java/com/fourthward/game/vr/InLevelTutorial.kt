package com.fourthward.game.vr

import com.fourthward.game.core.Box4
import com.fourthward.game.core.FourthwardGame
import com.fourthward.game.core.GeometryExhibits
import com.fourthward.game.core.HandLandmarks
import com.fourthward.game.core.HandPanelGesture
import com.fourthward.game.core.HandPanelGestureConfig
import com.fourthward.game.core.HandSurface
import com.fourthward.game.core.SliceFrame
import com.fourthward.game.core.SliceGeometry
import com.fourthward.game.core.SphereSection
import com.fourthward.game.core.Vec3
import com.fourthward.game.core.Vec4
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min

internal enum class TutorialCue(val clip: String, val text: String) {
    WALK_DIRECT("guide_walk_direct", "看那面青色的旗子。轻推左摇杆，咱们先走一小步。"),
    FLAG("guide_walk_flag", "看着青色的旗子。张开手向前伸，握拳，轻轻往回拉。第一步，慢慢来。"),
    TURN_CONTROLS("guide_turn_controls", "换张切片看看。左右推右摇杆，找找那面金色的旗子。"),
    SEARCH("guide_turn_search", "还没看到金旗吗？张开右手向前伸，掌心朝前。左右平移右手，转动切片找找看。"),
    PALM("guide_turn_palm", "右手张开，手背朝自己，掌心朝前。来，再试一次。"),
    OVERSHOT("guide_turn_overshot", "刚才那一闪就是它！慢慢往回转一点。"),
    APPROACH("guide_turn_approach", "对，就是它！保持这个角度，走过去吧。"),
    WALL("guide_wall_front", "绿旗被六面墙围住了。先别往前走，转动切片，咱们从墙外找条路。"),
    BOX("guide_wall_side", "这一面也没有门。你在盒子外面，绿旗在里面。看下方，我给你指路。"),
    EMPTY_SLICE("guide_wall_rotate", "先停下。墙和旗都看不见了？我还在。看下方的指引。"),
    SHOW("guide_wall_sandbox", "这一步确实不容易。低头打开三维教程，看看那个小人是怎么绕过去的。"),
    THROUGH("guide_wall_flag", "你绕进去了！六面墙，一面都没穿过。绿旗就在你身边了。"),
    SPHERE("guide_sphere_start", "还记得那天有人喊，球在变大吗？看看眼前的小球，转到四十五度，再转到一百三十五度，留意它什么时候消失。"),
    CUBE("guide_cube_start", "这回换个有棱角的家伙。先看正方体，再转到四十五度和九十度。每次停一停，看看宽度怎么变。"),
    COMPARE("guide_compare_start", "零度时，上下两个截面的形状和大小都一样。换个角度试试，转到四十五度，再到九十度，看看差别藏在哪儿。"),
    STAY("guide_observe_stay", "每到一个目标角度，先停一停。等右上角的目标变了，再接着转。"),
    STALLED_ROTATE("guidance_rotate", "试试这个方向。顺着黄色弧线，慢慢转动切片。"),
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
    private var flagOnSlice = false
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
    private var emptySeconds = 0.0
    private var hasWallSection = true
    private var checkedFrame: SliceFrame? = null
    private var nextCheck = 0.0
    private var routeLine: String? = null
    private var reminderDismissed = false
    private var wallCandidate: String? = null
    private var wallLookTime = 0.0
    private val palm = HandPanelGesture(HandPanelGestureConfig(facingSurface = HandSurface.BACK))
    private var previousWrongPalm: Vec3? = null
    private var badSwipeTravel = 0.0
    private var badSwipeTime = 0.0

    val needsAttention: Boolean get() = time - lastProgress >= 60.0
    fun viewedSandbox() { lastProgress = time }
    fun finish(): Boolean = game.completed && game.level.id == "around" && spoken.add(TutorialCue.THROUGH)

    /** Reuse the normal subtitle lane. The nudge ends on a glance or after five seconds. */
    fun caption(cue: TutorialCue?, lookingDown: Boolean): String? {
        if (!needsAttention) reminderDismissed = false
        if (lookingDown && needsAttention) reminderDismissed = true
        if (cue != null) {
            val route = routeLine
            return if (route != null && (cue == TutorialCue.EMPTY_SLICE || cue == TutorialCue.BOX))
                "${cue.text}\n$route" else cue.text
        }
        if (game.completed) return null
        // An instruction to look below must survive the glance, even after its clip ends.
        val recovery = routeLine.takeIf { game.level.id == "around" }
        if (lookingDown) return recovery
        if (needsAttention && !reminderDismissed && time - lastProgress < 65.0) {
            val tip = "↓ 卡住了吗？低头看看三维教程吧。"
            return if (recovery == null) tip else "$tip\n$recovery"
        }
        return routeLine ?: game.observationInstruction
    }

    fun obsolete(cue: TutorialCue, hands: Boolean = true): Boolean = when (cue) {
        TutorialCue.EMPTY_SLICE -> hasWallSection || heldFlag > 0
        TutorialCue.WALL, TutorialCue.BOX -> rotationTravel >= .035 || heldFlag > 0
        TutorialCue.SEARCH -> !hands || heldFlag >= .15
        TutorialCue.TURN_CONTROLS, TutorialCue.OVERSHOT -> heldFlag >= .15
        // Looking down at one's hands is part of following the first lesson.
        TutorialCue.FLAG -> !hands || !flagOnSlice
        TutorialCue.WALK_DIRECT -> !flagOnSlice
        TutorialCue.APPROACH -> heldFlag == 0.0
        TutorialCue.PALM -> !hands || time - latestRotation < .3
        else -> false
    }

    fun interruptTracking() {
        searchHeading = null
        previousFeet = null
        heldFlag = 0.0
        emptySeconds = 0.0
        routeLine = null
        nextCheck = time
        wallCandidate = null
        wallLookTime = 0.0
        palm.reset()
        clearPalmSample()
    }

    fun update(dt: Double, localForward: Vec3, head: VrTrackingMath.Pose, right: HandLandmarks?,
               rotatedRadians: Double, canSpeak: Boolean, hands: Boolean = true): TutorialCue? {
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
            "walk", "turn", "around" -> movementCue(dt, localForward, head, if (hands) right else null, approach)
            else -> observationCue()
        }
        if (cue == null || !canSpeak || !spoken.add(cue)) return null
        return when {
            !hands && cue == TutorialCue.FLAG -> TutorialCue.WALK_DIRECT
            !hands && cue == TutorialCue.SEARCH -> TutorialCue.TURN_CONTROLS
            else -> cue
        }
    }

    private fun movementCue(dt: Double, forward: Vec3, head: VrTrackingMath.Pose,
                            right: HandLandmarks?, approach: Double): TutorialCue? {
        val goal = SliceGeometry.sliceSphere(game.level.goal, game.frame)
        flagOnSlice = goal != null && goal.radius >= .085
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

        if (time >= nextCheck) {
            nextCheck = time + .12
            val lost = game.level.id == "around" && (rotationTravel >= .035 || seenAnotherWall ||
                wallFirstSeen?.let { time - it >= 4 } == true || time >= 8) ||
                game.level.id == "turn" && (rotationTravel >= .50 || time >= 8) ||
                game.level.id == "walk" && time >= 5
            routeLine = if (lost && !visible && abs(forward.y) < .90)
                MovementGuide.next(game)?.text(forward, game.frame.angleRadians) else null
        }
        if (visible) routeLine = null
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
        if (checkedFrame !== game.frame) {
            checkedFrame = game.frame
            hasWallSection = game.renderSections().any { it.source.solid }
        }
        emptySeconds = if (rotated && !hasWallSection && heldFlag == 0.0) emptySeconds + dt else 0.0
        return when {
            emptySeconds >= .45 && routeLine != null && TutorialCue.EMPTY_SLICE !in spoken -> TutorialCue.EMPTY_SLICE
            !rotated && wall == "tutorial-wall" && wallFirstSeen != null && TutorialCue.WALL !in spoken -> TutorialCue.WALL
            !rotated && seenAnotherWall && wall in SIDE_WALLS && TutorialCue.BOX !in spoken -> TutorialCue.BOX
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
            observed > 0 && error <= 6.0 && time - latestRotation >= .2 &&
                GeometryExhibits.matches(topic, observed, game.world, game.frame, game.playerFootWorld(), game.level.start) -> TutorialCue.STAY
            else -> null
        }
    }

    private companion object {
        val SIDE_WALLS = setOf("tutorial-wall-left", "tutorial-wall-right", "tutorial-wall-back")
    }
}
