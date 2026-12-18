package com.fourthward.game.vr

import com.fourthward.game.core.HandContactGesture
import com.fourthward.game.core.HandLandmarks
import com.fourthward.game.core.Vec3

/** A stroke belongs to the input that started it. Losing tracking must never close a polygon. */
internal class BoundaryStroke(private val contour: RoomContour) {
    data class Pointer(val target: Vec3?, val pressed: Boolean, val isController: Boolean = false)
    enum class Phase { IDLE, DRAWING, CLOSED, INTERRUPTED, REVIEW }

    private val optical = Array(2) { HandContactGesture() }
    private var source = -1
    private var released = BooleanArray(0)
    private var preferred = -1
    private var interrupted = false
    private var contactLost = false
    private var pausedSeconds = 0.0
    private var awaitingConfirmation = false
    var cursor: Vec3? = null
        private set
    var message: String? = null
        private set
    val captured get() = source >= 0
    val canConfirm get() = awaitingConfirmation || contour.hasRepairPreview
    val phase get() = when {
        canConfirm -> Phase.REVIEW
        interrupted -> Phase.INTERRUPTED
        !captured -> Phase.IDLE
        contour.draftClosed -> Phase.CLOSED
        else -> Phase.DRAWING
    }

    fun reset() {
        source = -1
        released.fill(false)
        preferred = -1
        clearInterruption()
        awaitingConfirmation = false
        cursor = null
        message = null
        optical.forEach { it.reset() }
        contour.cancel()
    }

    fun pointer(hand: HandLandmarks?, side: Int, head: Vec3, dt: Double, floor: Double): Pointer? {
        val (tip, down) = FloorInk.tip(optical[side], hand, dt) ?: return null
        return Pointer(RoomContour.floorTarget(tip, tip - head, floor), down)
    }

    fun controller(data: FloatArray, side: Int, floor: Double): Pointer? {
        val aim = ControllerAim.read(data, side) ?: return null
        return Pointer(RoomContour.floorTarget(aim.origin, aim.direction, floor), aim.held, isController = true)
    }

    /** There is no release edge across a gap in tracking or in the room preview. */
    fun interrupt(elapsedSeconds: Double = 0.0) {
        released.fill(false)
        if (captured) pause(elapsedSeconds, lostSource = true)
    }

    fun confirm(head: Vec3): Boolean {
        if (!canConfirm) return false
        val confirmed = if (contour.hasRepairPreview) contour.confirmRepair(head) else contour.finish(head)
        message = if (confirmed) null else contour.error ?: message
        if (confirmed) awaitingConfirmation = false
        return confirmed
    }

    fun update(points: List<Pointer?>, head: Vec3, floor: Double, elapsedSeconds: Double = 0.0): Boolean {
        if (canConfirm) return false
        if (released.size != points.size) released = BooleanArray(points.size)
        // A controller (or optical hand) first appearing already held has no press edge.
        // Input from the other hand cannot arm it or finish a stroke on its behalf.
        fun newPress(i: Int): Boolean = released[i] && points[i]?.let { it.pressed && it.target != null } == true
        val pressedSource = points.indices.firstOrNull { newPress(it) && points[it]?.isController == true }
            ?: points.indices.firstOrNull(::newPress)
        points.forEachIndexed { i, point -> released[i] = point != null && !point.pressed }
        if (source < 0) {
            if (pressedSource == null) {
                if (!contour.drawing) contour.begin(floor)
                cursor = points.getOrNull(preferred)?.target
                    ?: points.firstNotNullOfOrNull { it?.takeIf(Pointer::isController)?.target }
                    ?: points.firstNotNullOfOrNull { it?.target }
                return false
            }
            source = pressedSource
            preferred = source
            // A clean release or a long occlusion keeps the visible draft. Only a fresh
            // press by its end can extend it. Starting elsewhere deliberately replaces it.
            if (!contour.canResumeAt(checkNotNull(points[source]?.target))) contour.begin(floor)
            message = null
        }
        val current = points.getOrNull(source)
        if (current == null) {
            pause(elapsedSeconds, lostSource = true)
            return false
        }
        // The runtime can stop submitting frames altogether. A large wall-time gap is
        // as uncertain as a sampled tracking dropout even if the new pose looks valid.
        if (pausedSeconds + elapsedSeconds > MAX_GAP_SECONDS && contour.pointCount > 0) {
            pause(elapsedSeconds, lostSource = true)
            return false
        }
        val target = current.target
        if (!current.pressed) {
            if (contactLost) {
                leaveDraft()
                return false
            }
            // Finger opening can shift the pointing ray off the floor. A valid release still
            // finishes an already closed path using the last trustworthy floor sample.
            if (target != null && (!interrupted || contour.resumesNear(target))) contour.add(target)
            cursor = target
            source = -1
            clearInterruption()
            val accepted = contour.finish(head)
            message = when {
                accepted -> null
                contour.canResume -> RESUME_HINT
                else -> contour.error
            }
            return accepted
        }
        if (target == null) {
            if (!contour.draftNearStart) pause(elapsedSeconds, lostSource = false)
            return false
        }
        if (interrupted && !contour.resumesNear(target)) {
            leaveDraft()
            return false
        }
        clearInterruption()
        message = null
        cursor = target
        contour.add(target)
        return false
    }

    private fun pause(elapsedSeconds: Double, lostSource: Boolean) {
        cursor = null
        if (contour.draftNearStart) {
            awaitingConfirmation = true
            source = -1
            clearInterruption()
            message = "轮廓已回到起点附近。检查后选择「确认活动区」。"
            return
        }
        interrupted = true
        contactLost = contactLost || lostSource
        if (elapsedSeconds.isFinite() && elapsedSeconds > 0.0) pausedSeconds += elapsedSeconds
        if (pausedSeconds > MAX_GAP_SECONDS) leaveDraft()
        else message = "追踪暂时中断。保持捏合或按住扳机，指回画线末端。"
    }

    private fun leaveDraft() {
        source = -1
        cursor = null
        released.fill(false)
        optical.forEach { it.reset() }
        clearInterruption()
        message = if (contour.canResume) RESUME_HINT else contour.error
    }

    private fun clearInterruption() {
        interrupted = false
        contactLost = false
        pausedSeconds = 0.0
    }

    private companion object {
        const val MAX_GAP_SECONDS = FloorInk.TRACKING_GRACE
        const val RESUME_HINT = "松手后从画线末端接画，换个位置起笔可重画。"
    }
}
