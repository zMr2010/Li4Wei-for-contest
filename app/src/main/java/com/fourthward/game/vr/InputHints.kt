package com.fourthward.game.vr

import com.fourthward.game.core.InputControllerState
import com.fourthward.game.core.LessonGesture
import kotlin.math.abs
import kotlin.math.hypot

/** Follow the last intentional input. An idle controller should not replace hand instructions. */
internal class InputHints(initialController: Boolean = false) {
    var controllerMode = initialController
        private set

    fun hand() { controllerMode = false }

    fun controller(sample: InputControllerState?, clicked: Boolean) {
        if (clicked || sample != null && (
                sample.leftConnected && (sample.menu || sample.reference || sample.restart || sample.selectNext ||
                    hypot(sample.leftX, sample.leftY) > .18) ||
                sample.rightConnected && (sample.activate || sample.reset || sample.nextLevel || abs(sample.rightX) > .18)
            )) controllerMode = true
    }

    fun panelHint(): String = if (controllerMode) "用手柄指向按钮 · 按扳机确认" else POKE_HINT

    companion object {
        const val POKE_HINT = "食指戳按按钮，收回确认"
        const val AREA_HINT = "朝着地面捏合手指，或按住手柄扳机"
    }

    fun lessonHint(gesture: LessonGesture): String {
        if (!controllerMode) return gesture.hint
        return when (gesture) {
            LessonGesture.WALK -> "推动左摇杆移动"
            LessonGesture.ROTATE_RIGHT -> "向右推右摇杆增大角度"
            LessonGesture.ROTATE_LEFT -> "向左推右摇杆减小角度"
            LessonGesture.ROTATE -> "左右推动右摇杆旋转切面"
            LessonGesture.ROTATE_THEN_WALK -> "先用右摇杆旋转，再用左摇杆移动"
            LessonGesture.PANEL -> "用手柄指向按钮，按扳机确认"
        }
    }
}
