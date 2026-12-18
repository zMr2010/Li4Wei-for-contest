package com.fourthward.game.core

import kotlin.math.abs
import kotlin.math.roundToInt

/** An occupied bay is the obstruction itself. No flags, switches or remote actions move it. */
class StoneRun(val course: StoneCourse) {
    data class Slide(val index: Int, val from: Bay, val direction: Passage, val progress: Double) {
        val destination get() = from + direction
        val center get() = from.center + direction.unit *
            (StoneWorld.SPAN * progress * progress * (3.0 - 2.0 * progress))
    }

    enum class Face { FIXED, JAMMED, FREE }
    var stones = course.stones
        private set
    var slide: Slide? = null
        private set
    var pushes = 0
        private set
    var world = course.initialWorld
        private set
    var contact: String? = null
        private set
    private var messageTime = 0.0
    private var lastTouch = Vec4.ZERO
    fun feedback(feet: Vec4) = contact?.takeIf { (feet - lastTouch).lengthSquared() < .81 }

    fun face(bay: Bay, push: Passage): Face = when {
        !course.onRail(bay, push) || push.reverse !in course.edges(bay) -> Face.FIXED
        bay + push in stones -> Face.JAMMED
        else -> Face.FREE
    }

    private fun say(text: String, seconds: Double) {
        contact = text
        messageTime = seconds
    }

    // A push starts at a short reach. Keep the moving face out of the eyes,
    // without reducing ordinary doorway clearance or changing the tracked camera.
    private fun extent(radius: Double) = StoneWorld.HALF + maxOf(.54, radius)

    internal fun blocks(start: Vec4, end: Vec4, radius: Double): Boolean {
        if (course.architecture.blocks(start, end, radius)) return true
        val s = slide
        val extent = extent(radius)
        for (index in stones.indices) {
            val center = stones[index].center
            if (s != null && s.index == index) {
                // Reserve only the remaining stroke. The space behind a moving stone opens
                // continuously. A real step from another bay cannot put the body in its path.
                val p = s.center
                val half = (s.destination.center - p) * .5
                if (StoneWorld.sweeps(start, end, p + half, extent + abs(half.x),
                        extent + abs(half.y), extent + abs(half.w))) return true
            } else if (StoneWorld.sweeps(start, end, center, extent, extent, extent)) return true
        }
        return false
    }

    /** Called only at the first collision along an accepted walk, never on a turn or menu click. */
    internal fun contact(start: Vec4, end: Vec4, radius: Double): Boolean {
        if (slide != null) return false
        val delta = (end - start).copy(z = .0)
        val length = delta.length()
        if (length < 1e-8) return false
        // The capsule solver treats a tangency within 1e-10 m² as contact.
        val reach = extent(radius) + 1e-6
        for ((index, bay) in stones.withIndex()) {
            val center = bay.center
            if (!StoneWorld.sweeps(start, end, center, reach, reach, reach)) continue
            val offset = (center - start).copy(z = .0)
            val push = Passage.entries.maxBy { offset.dot(it.unit) }
            val normal = push.unit
            if (delta.dot(normal) < .30 * length || offset.dot(normal) < reach - .002) continue
            val approach = bay + push.reverse
            if (push.reverse !in course.edges(bay) || approach in stones) continue
            lastTouch = start
            val side = offset - normal * offset.dot(normal)
            if (maxOf(abs(side.x), abs(side.y), abs(side.w)) > StoneWorld.OPEN - radius + .045) {
                say("往石面中央靠一点，再朝它走。", 2.5)
                return false
            }
            when (face(bay, push)) {
                Face.FIXED -> say("这面推不动。", 3.8)
                Face.JAMMED -> say("另一块石头顶住了它。先绕去挪开那块。", 3.8)
                Face.FREE -> {
                    slide = Slide(index, bay, push, .0)
                    pushes++
                    say("石头移开了。看看它原来挡住了什么。", 1.8)
                    return true
                }
            }
            return false
        }
        return false
    }

    /** Only the stone moves. A paused scene has no simulation clock. */
    internal fun advance(seconds: Double): Boolean {
        if (seconds <= .0 || !seconds.isFinite()) return false
        val dt = seconds.coerceAtMost(.1)
        messageTime -= dt
        if (messageTime <= 0.0) contact = null
        val s = slide ?: return false
        val moved = s.copy(progress = (s.progress + dt / .76).coerceAtMost(1.0))
        if (moved.progress >= 1.0 - 1e-10) {
            stones = stones.mapIndexed { index, bay -> if (s.index == index) s.destination else bay }
            slide = null
        } else slide = moved
        world = course.architecture.world(stones.mapIndexed { index, bay ->
            if (index == s.index) moved.center else bay.center
        })
        return true
    }

    fun at(feet: Vec4): Bay {
        val point = feet * (1 / StoneWorld.SPAN)
        val cell = Bay(point.x.roundToInt(), point.y.roundToInt(), -point.w.roundToInt())
        if (cell in course.bays && cell !in stones) return cell
        return course.bays.asSequence().filter { it !in stones }.minBy { (it.center - feet).lengthSquared() }
    }

    /** Guides are optional and recomputed for the actual route. No scripted sequence is enforced. */
    private data class State(val at: Bay, val blocks: List<Bay>)
    private var lastState: State? = null
    private var nextStep: Passage? = null

    internal fun next(at: Bay): Passage? {
        if (slide != null || at == course.exit) return null
        val start = State(at, stones)
        if (start == lastState) return nextStep
        lastState = start
        nextStep = null
        val queue = ArrayDeque<State>()
        val first = mutableMapOf<State, Passage?>(start to null)
        queue.add(start)
        while (queue.isNotEmpty()) {
            val here = queue.removeFirst()
            for (d in course.edges(here.at)) {
                val dest = here.at + d
                val blocks = if (dest !in here.blocks) here.blocks else {
                    if (!course.onRail(dest, d) || dest + d in here.blocks) continue
                    here.blocks.map { if (it == dest) it + d else it }
                }
                val candidate = State(dest, blocks)
                if (candidate in first) continue
                val step = first.getValue(here) ?: d
                if (dest == course.exit) {
                    nextStep = step
                    return step
                }
                first[candidate] = step
                queue.add(candidate)
            }
        }
        return null
    }

    internal data class Approach(val direction: Passage, val delta: Vec4, val angle: Double,
                                 val centering: Boolean, val pushing: Boolean)

    /** A hint follows the current feet and stone positions. Cross the centre of a junction
     * before turning into a side passage. A hidden lateral offset must be corrected first. */
    internal fun approach(feet: Vec4, frame: SliceFrame): Approach? {
        if (slide != null) return null
        val at = at(feet)
        val step = next(at)
        val center = (at.center - feet).copy(z = .0)
        val correction = Passage.entries.filter { step == null || it.axis != step.axis }
            .maxBy { it.unit.dot(center) }
        val centering = step == null || center.dot(correction.unit) > .68
        val direction = if (centering) correction else checkNotNull(step)
        val distance = center.dot(direction.unit)
        val delta = if (centering) direction.unit * distance else
            direction.unit * (StoneWorld.SPAN + distance)
        val turn = if (direction.axis == 2) 0.0 else Math.IEEEremainder(
            direction.axis * Math.PI * .5 - frame.angleRadians, Math.PI)
        return Approach(direction, delta, turn.takeIf { abs(it) > Math.toRadians(8.0) } ?: 0.0,
            centering, !centering && at + direction in stones)
    }

    fun hint(tier: Int, feet: Vec4, frame: SliceFrame, viewForward: Vec3 = Vec3(.0, .0, -1.0)): String? {
        if (tier == 0) return null
        if (tier == 1) return course.clue
        val path = approach(feet, frame) ?: return "等巨石滑开，再走进它刚才占的位置。"
        if (path.angle != .0) return if (path.direction.axis == 0)
            "转动切片，在 0° 或 180° 找横向通路。" else
            "转动切片，在 90° 或 270° 找侧廊。"
        val move = Vec3(path.delta.dot(frame.right), 0.0, path.delta.w)
        val forward = viewForward.copy(y = .0)
        val ahead = move.dot(forward)
        val right = move.dot(Vec3(-forward.z, .0, forward.x))
        val side = when {
            abs(ahead) > abs(right) && ahead < 0.0 -> "转身"
            abs(ahead) > abs(right) -> "向前"
            right > 0.0 -> "向右"
            else -> "向左"
        }
        val action = when {
            path.centering && at(feet) == course.exit -> "走进金旗脚下的光圈。"
            path.centering -> "先回到路中央，留出转向的空间。"
            path.pushing -> "朝金色双箭头走，把石头推开。"
            else -> "沿通路走到下一处路口。"
        }
        return "$side，$action"
    }
}
