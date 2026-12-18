package com.fourthward.game.vr

import com.fourthward.game.core.InputFrame
import com.fourthward.game.core.NormalizedButtonRect
import com.fourthward.game.core.PalmAction
import com.fourthward.game.core.PalmPanelSpec
import kotlin.math.abs
import kotlin.math.hypot

/** Startup practice uses the same recognized events as gameplay. */
internal class HandSetup(val canSkip: Boolean = false) {
    enum class Step(val title: String, val instructions: String) {
        SUMMON("打开掌心面板", "张开任一只手，掌心朝自己或朝上。\n停稳 $PANEL_SUMMON_SECONDS 秒，等黄色进度环填满。"),
        POKE("直接戳按面板", "食指碰一下「练习按钮」，斜着也行。\n按钮亮起后，收回手指确认。"),
        CLOSE("收起掌心面板", "先张开手，把手伸到面板中央，贴近面板后再原地握拳。若已握拳，先松开再握。"),
        PULL("抓握移动", "伸手握拳，往回拉就前进。从左前方拉回来就向左前走。想后退，在胸前握拳往前推。"),
        ROTATE("横移右手转动切片", "张开右手向前伸，掌心朝前，手背朝自己。保持张手，左右横移。出现虚线后沿线横移。"),
        CONTROLLER_WALK("用手柄移动", "推动左摇杆，练习移动。游戏中也可以在活动区内直接走动。"),
        CONTROLLER_ROTATE("用手柄旋转切面", "左右推动右摇杆，练习旋转切面。");

        val controllerPractice get() = this == CONTROLLER_WALK || this == CONTROLLER_ROTATE
    }

    var step = Step.SUMMON
        private set
    var complete = false
        private set
    val showReminder get() = !canSkip && step == Step.SUMMON
    private var travel = 0.0

    val title: String
        get() = when (step) {
            Step.CONTROLLER_WALK -> "1 / 2  ${step.title}"
            Step.CONTROLLER_ROTATE -> "2 / 2  ${step.title}"
            else -> "${step.ordinal + 1} / ${Step.ROTATE.ordinal + 1}  ${step.title}"
        }

    fun begin(controller: Boolean) {
        step = if (controller) Step.CONTROLLER_WALK else Step.SUMMON
        complete = false
        travel = 0.0
    }

    fun apply(frame: InputFrame): Boolean {
        if (complete) return false
        val passed = when (step) {
            Step.CONTROLLER_WALK -> {
                travel += hypot(frame.moveRightMeters, frame.moveForwardMeters)
                travel >= .05
            }
            Step.CONTROLLER_ROTATE -> {
                travel += abs(frame.thetaRadians)
                travel >= Math.toRadians(6.0)
            }
            else -> false
        }
        if (passed) advance()
        return passed
    }

    fun apply(frame: VrHandControls.Frame): Boolean {
        if (complete || frame.action == PalmAction.HOME) return false
        val passed = when (step) {
            Step.SUMMON -> frame.opened
            Step.POKE -> frame.action == PalmAction.CONTEXT && frame.clickedByPoke
            Step.CLOSE -> frame.closed
            Step.PULL -> {
                travel += frame.pullMovement.length()
                travel >= .05
            }
            Step.ROTATE -> {
                travel += frame.rotation.deltaRadians
                abs(travel) >= Math.toRadians(12.0)
            }
            Step.CONTROLLER_WALK, Step.CONTROLLER_ROTATE -> false
        }
        if (passed) advance()
        return passed
    }

    private fun advance() {
        complete = step == Step.ROTATE || step == Step.CONTROLLER_ROTATE
        if (!complete) step = Step.entries[step.ordinal + 1]
        travel = 0.0
    }

    companion object {
        const val CONTROLLER_MODE = "CONTROLLER"
        const val POKE_MODE = "POKE"

        // Old saved modes only prove that this player has already practiced.
        fun maySkip(previousLaunch: Boolean, returning: Boolean, storedMode: Any?): Boolean =
            previousLaunch || returning || storedMode == CONTROLLER_MODE || storedMode == POKE_MODE ||
                storedMode == "PINCH" || storedMode == "DWELL"

        private val start = PalmPanelSpec(560, 240, .40, listOf(
            NormalizedButtonRect(PalmAction.BACK, .05, .73, .54, .94),
            NormalizedButtonRect(PalmAction.SELECT_CONTROLLER, .58, .73, .95, .94),
        ))
        private val controllerPractice = PalmPanelSpec(560, 240, .40, listOf(
            NormalizedButtonRect(PalmAction.CONTEXT, .05, .72, .57, .94),
            NormalizedButtonRect(PalmAction.BACK, .61, .72, .95, .94),
        ))
        private val practice = PalmPanelSpec(560, 240, .40, listOf(
            NormalizedButtonRect(PalmAction.CONTEXT, .04, .72, .32, .94),
            NormalizedButtonRect(PalmAction.SELECT_CONTROLLER, .36, .72, .64, .94),
            NormalizedButtonRect(PalmAction.BACK, .68, .72, .96, .94),
        ))
        private val instruction = PalmPanelSpec(560, 240, .40, listOf(
            NormalizedButtonRect(PalmAction.SELECT_CONTROLLER, .05, .73, .54, .94),
            NormalizedButtonRect(PalmAction.BACK, .58, .73, .95, .94),
        ))

        private val layouts = Step.entries.associateWith { step ->
            when (step) {
                Step.SUMMON -> start
                Step.POKE -> practice
                Step.CONTROLLER_WALK, Step.CONTROLLER_ROTATE -> controllerPractice
                Step.CLOSE, Step.PULL, Step.ROTATE -> instruction
            }
        }
        private val requiredLayouts = layouts.mapValues { (_, layout) ->
            layout.copy(buttons = layout.buttons.filterNot { it.action == PalmAction.BACK })
        }
    }

    fun layout(): PalmPanelSpec = (if (canSkip) layouts else requiredLayouts).getValue(step)
}
