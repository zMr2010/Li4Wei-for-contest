package com.fourthward.game.vr

import com.fourthward.game.core.InputFrame
import com.fourthward.game.core.NormalizedButtonRect
import com.fourthward.game.core.PalmAction
import com.fourthward.game.core.PalmPanelSpec
import kotlin.math.abs
import kotlin.math.hypot

/** Startup practice uses the same recognized events as gameplay. */
internal class HandSetup(val canSkip: Boolean = false) {
    enum class Step(val title: String, val instructions: String, val mode: HandInteractionMode? = null) {
        SUMMON("打开掌心面板", "张开任一只手，掌心朝自己或朝上，保持 $PANEL_SUMMON_SECONDS 秒，等掌心的黄色进度环填满。"),
        PINCH("远处指向，再捏合", "用食指指向练习按钮，等光标落在上面，再捏合拇指和食指。捏住会锁定按钮，松开即确认。", HandInteractionMode.PINCH),
        POKE("直接戳按面板", "用灰色手模型的食指尖对准按钮，向前戳一下。按下后把手指收回，就能再戳。", HandInteractionMode.POKE),
        DWELL("指向并停留", "用食指指向同一个按钮，等光标下的进度走满约 1 秒。选好后移开，才能重新停留。", HandInteractionMode.DWELL),
        CLOSE("收起掌心面板", "把任一只手放到面板正前方，握拳一次。"),
        PULL("抓握回拉前进", "原地面向前方，伸出任一只手，握拳后往胸前回拉。练习时你的位置不会移动。"),
        ROTATE("横移右手转动切片", "右手前伸，手掌张开、掌心朝前。向左或向右横移，沿出现的浅青轨迹继续移动。"),
        CHOICE("选择常用的面板操作", "选择一种常用的面板操作，完成引导。"),
        CONTROLLER_WALK("用手柄或键盘移动", "推动左摇杆或按 WASD，练习移动。游戏中也可以在活动区内直接走动。"),
        CONTROLLER_ROTATE("用手柄或键盘旋转切面", "左右推动右摇杆或按 Q / E，练习旋转切面。");

        val controllerPractice get() = this == CONTROLLER_WALK || this == CONTROLLER_ROTATE
    }

    var step = Step.SUMMON
        private set
    private var travel = 0.0

    val title: String
        get() = when (step) {
            Step.CONTROLLER_WALK -> "1 / 2  ${step.title}"
            Step.CONTROLLER_ROTATE -> "2 / 2  ${step.title}"
            else -> "${step.ordinal + 1} / ${Step.CHOICE.ordinal + 1}  ${step.title}"
        }

    fun begin(controller: Boolean) {
        step = if (controller) Step.CONTROLLER_WALK else Step.SUMMON
        travel = 0.0
    }

    /** Returns true when the current controller exercise has been practiced. */
    fun apply(frame: InputFrame): Boolean = when (step) {
        Step.CONTROLLER_WALK -> {
            travel += hypot(frame.moveRightMeters, frame.moveForwardMeters)
            if (travel >= .05) {
                step = Step.CONTROLLER_ROTATE
                travel = 0.0
                true
            } else false
        }
        Step.CONTROLLER_ROTATE -> {
            travel += abs(frame.thetaRadians)
            travel >= Math.toRadians(6.0)
        }
        else -> false
    }

    fun apply(frame: VrHandControls.Frame): Boolean {
        val passed = when (step) {
            Step.SUMMON -> frame.opened
            Step.PINCH -> frame.action == PalmAction.CONTEXT && frame.clickedByPinch
            Step.POKE -> frame.action == PalmAction.CONTEXT && frame.clickedByPoke
            Step.DWELL -> frame.action == PalmAction.CONTEXT && frame.clickedByDwell
            Step.CLOSE -> frame.closed
            Step.PULL -> {
                travel += frame.forwardMeters
                travel >= .05
            }
            Step.ROTATE -> {
                travel += frame.rotation.deltaRadians
                abs(travel) >= Math.toRadians(12.0)
            }
            Step.CHOICE, Step.CONTROLLER_WALK, Step.CONTROLLER_ROTATE -> false
        }
        if (passed) {
            step = Step.entries[step.ordinal + 1]
            travel = 0.0
        }
        return passed
    }

    companion object {
        const val CONTROLLER_MODE = "CONTROLLER"

        fun maySkip(previousLaunch: Boolean, returning: Boolean, storedMode: Any?): Boolean =
            previousLaunch || returning || storedMode == CONTROLLER_MODE ||
                HandInteractionMode.entries.any { it.name == storedMode }

        fun startingMode(stored: Any?): HandInteractionMode? = when (stored) {
            CONTROLLER_MODE -> null
            else -> HandInteractionMode.entries.firstOrNull { it.name == stored } ?: HandInteractionMode.PINCH
        }

        val start = PalmPanelSpec(560, 240, .40, listOf(
            NormalizedButtonRect(PalmAction.BACK, .05, .73, .54, .94),
            NormalizedButtonRect(PalmAction.SELECT_CONTROLLER, .58, .73, .95, .94),
        ))
        val practice = PalmPanelSpec(560, 240, .40, listOf(
            NormalizedButtonRect(PalmAction.CONTEXT, .05, .72, .57, .94),
            NormalizedButtonRect(PalmAction.BACK, .61, .72, .95, .94),
        ))
        val skipFromPractice = practice.copy(buttons = practice.buttons.filter { it.action == PalmAction.BACK })
        val instruction = PalmPanelSpec(560, 240, .40, listOf(
            NormalizedButtonRect(PalmAction.BACK, .61, .73, .95, .94),
        ))
        val choices = PalmPanelSpec(560, 284, .40, listOf(
            NormalizedButtonRect(PalmAction.SELECT_PINCH, .04, .61, .32, .82),
            NormalizedButtonRect(PalmAction.SELECT_POKE, .36, .61, .64, .82),
            NormalizedButtonRect(PalmAction.SELECT_DWELL, .68, .61, .96, .82),
            NormalizedButtonRect(PalmAction.BACK, .34, .85, .66, .985),
        ))
        val settings = choices

        private val layouts = Step.entries.associateWith { step ->
            when (step) {
                Step.SUMMON -> start
                Step.PINCH, Step.POKE, Step.DWELL, Step.CONTROLLER_WALK, Step.CONTROLLER_ROTATE -> practice
                Step.CLOSE, Step.PULL, Step.ROTATE -> instruction
                Step.CHOICE -> choices
            }
        }
        private val requiredLayouts = layouts.mapValues { (_, layout) ->
            layout.copy(buttons = layout.buttons.filterNot { it.action == PalmAction.BACK })
        }

        fun selection(action: PalmAction) = when (action) {
            PalmAction.SELECT_PINCH -> HandInteractionMode.PINCH
            PalmAction.SELECT_POKE -> HandInteractionMode.POKE
            PalmAction.SELECT_DWELL -> HandInteractionMode.DWELL
            else -> null
        }

        fun selectionLabel(mode: HandInteractionMode) = when (mode) {
            HandInteractionMode.PINCH -> "射线捏合"
            HandInteractionMode.POKE -> "直接戳按"
            HandInteractionMode.DWELL -> "悬停选择"
        }
    }

    fun layout(): PalmPanelSpec = (if (canSkip) layouts else requiredLayouts).getValue(step)
}

internal val HandInteractionMode?.panelHint: String
    get() = when (this) {
        HandInteractionMode.PINCH -> "指向按钮 · 捏合后松开"
        HandInteractionMode.POKE -> "用食指戳按按钮"
        HandInteractionMode.DWELL -> "指向按钮 · 停留 1 秒"
        null -> "捏合、戳按或指向停留"
    }
