package com.fourthward.game.core

import kotlin.math.hypot

/** Device-independent input, consumed once per simulation tick. */
enum class InputCommand {
    TOGGLE_DEBUG_PANEL, RESET_ANGLE, TOGGLE_REFERENCE, RESTART_LEVEL, NEXT_LEVEL,
    SELECT_NEXT_CONTROL, ACTIVATE_CONTROL,
}

data class InputFrame(
    val moveRightMeters: Double = 0.0,
    val moveForwardMeters: Double = 0.0,
    val thetaRadians: Double = 0.0,
    val commands: List<InputCommand> = emptyList(),
    val moveUpMeters: Double = 0.0,
)

/** A copied controller sample; the adapter must mark absent controllers as disconnected. */
data class InputControllerState(
    val leftConnected: Boolean = false,
    val rightConnected: Boolean = false,
    val leftX: Double = 0.0,
    val leftY: Double = 0.0,
    val rightX: Double = 0.0,
    val menu: Boolean = false,
    val activate: Boolean = false,
    val reset: Boolean = false,
    val reference: Boolean = false,
    val restart: Boolean = false,
    val nextLevel: Boolean = false,
    val selectNext: Boolean = false,
)

/**
 * No Android or SDK dependency. Event callbacks may run on the tracking thread; frame() runs on
 * the scene thread. Focus changes clear both held input and queued actions, never replaying them.
 */
class InputState(
    private val walkMetersPerSecond: Double = 1.5,
    private val thetaRadiansPerSecond: Double = 1.0,
    private val deadzone: Double = 0.18,
    private val controllerTimeoutNanos: Long = 350_000_000L,
) {
    init {
        require(walkMetersPerSecond.isFinite() && walkMetersPerSecond >= 0.0)
        require(thetaRadiansPerSecond.isFinite() && thetaRadiansPerSecond >= 0.0)
        require(deadzone.isFinite() && deadzone >= 0.0 && deadzone < 1.0)
        require(controllerTimeoutNanos > 0)
    }

    private var enabled = false
    private val commands = ArrayDeque<InputCommand>()
    private var controller: InputControllerState? = null
    private var controllerAtNanos = 0L

    @Synchronized
    fun setEnabled(value: Boolean) {
        if (enabled != value || !value) clear()
        enabled = value
    }

    @Synchronized
    fun controller(sample: InputControllerState?, nowNanos: Long) {
        if (!enabled || sample == null) {
            controller = null
            return
        }
        val old = controller?.takeIf { isFresh(nowNanos) }
        fun rising(current: Boolean, previous: Boolean, command: InputCommand) {
            if (current && !previous) enqueue(command)
        }
        rising(sample.leftConnected && sample.menu, old?.let { it.leftConnected && it.menu } == true, InputCommand.TOGGLE_DEBUG_PANEL)
        rising(sample.rightConnected && sample.activate, old?.let { it.rightConnected && it.activate } == true, InputCommand.ACTIVATE_CONTROL)
        rising(sample.rightConnected && sample.reset, old?.let { it.rightConnected && it.reset } == true, InputCommand.RESET_ANGLE)
        rising(sample.leftConnected && sample.reference, old?.let { it.leftConnected && it.reference } == true, InputCommand.TOGGLE_REFERENCE)
        rising(sample.leftConnected && sample.restart, old?.let { it.leftConnected && it.restart } == true, InputCommand.RESTART_LEVEL)
        rising(sample.rightConnected && sample.nextLevel, old?.let { it.rightConnected && it.nextLevel } == true, InputCommand.NEXT_LEVEL)
        rising(sample.leftConnected && sample.selectNext, old?.let { it.leftConnected && it.selectNext } == true, InputCommand.SELECT_NEXT_CONTROL)
        controller = sample
        controllerAtNanos = nowNanos
    }

    @Synchronized
    fun frame(deltaSeconds: Double, nowNanos: Long): InputFrame {
        if (!enabled) return InputFrame()
        val dt = if (deltaSeconds.isFinite()) deltaSeconds.coerceIn(0.0, 0.05) else 0.0
        val pad = controller?.takeIf { isFresh(nowNanos) }
        if (pad == null) controller = null
        val (right, forward) = if (pad?.leftConnected == true) radialDeadzone(pad.leftX, pad.leftY) else Pair(0.0, 0.0)
        val theta = if (pad?.rightConnected == true) radialDeadzone(pad.rightX, 0.0).first else 0.0
        val queued = commands.toList()
        commands.clear()
        return InputFrame(
            moveRightMeters = right * walkMetersPerSecond * dt,
            moveForwardMeters = forward * walkMetersPerSecond * dt,
            thetaRadians = theta * thetaRadiansPerSecond * dt,
            commands = queued,
        )
    }

    private fun isFresh(nowNanos: Long): Boolean {
        val age = nowNanos - controllerAtNanos
        return age >= 0L && age <= controllerTimeoutNanos
    }

    private fun radialDeadzone(rawX: Double, rawY: Double): Pair<Double, Double> {
        if (!rawX.isFinite() || !rawY.isFinite()) return Pair(0.0, 0.0)
        val x = rawX.coerceIn(-1.0, 1.0)
        val y = rawY.coerceIn(-1.0, 1.0)
        val length = hypot(x, y)
        if (length <= deadzone) return Pair(0.0, 0.0)
        val magnitude = ((length.coerceAtMost(1.0) - deadzone) / (1.0 - deadzone))
        return Pair(x / length * magnitude, y / length * magnitude)
    }

    private fun enqueue(command: InputCommand) {
        if (commands.size < 32) commands.addLast(command)
    }

    /** Discard queued actions while keeping a held trigger pressed across the page change. */
    @Synchronized
    fun clearForPageChange() {
        commands.clear()
    }

    private fun clear() {
        commands.clear()
        controller = null
    }
}
