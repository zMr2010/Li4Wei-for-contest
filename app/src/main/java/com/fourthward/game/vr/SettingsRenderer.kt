package com.fourthward.game.vr

import android.graphics.Canvas
import android.graphics.Color
import com.fourthward.game.core.PalmAction
import com.fourthward.game.core.PalmPanelLayout
import com.fourthward.game.core.UiThemeMode

/** Uses the same atlas, physical button rectangles and focus feedback as the game panel. */
internal object SettingsRenderer {
    fun drawPanel(c: Canvas, state: VrPanelState): Boolean {
        val confirming = state.layout === PalmPanelLayout.confirmClearUserData
        if (!confirming && state.layout !== PalmPanelLayout.settings) return false

        val p = state.theme.palette
        val width = state.layout.widthDp.toFloat()
        val red = if (state.theme == UiThemeMode.DARK) 0xffff9799.toInt() else 0xffa31d2b.toInt()
        Ink.card(c, width, state.layout.heightDp.toFloat(), p)
        Ink.box(c, 1f, 12f, 6f, 44f, if (confirming) red else p.accent)
        if (confirming) {
            Ink.text(c, "清空用户数据？", 16f, 39f, Ink.paint(28f, red, true))
            Ink.badge(c, "无法撤销", 16f, 53f, red, p.surface)
            Ink.paragraph(c, "将删除本机游戏进度、外观设置、教学和开场记录。游戏将恢复首次启动状态。",
                16f, 104f, state.layout.widthDp - 32, 70, Ink.paint(22f, p.ink))
            Ink.fitLine(c, state.interactionHint, 16f, 198f, width - 32f, Ink.paint(18f, p.muted))
        } else {
            Ink.text(c, "设置", 16f, 39f, Ink.paint(28f, p.ink, true))
            val hint = when {
                state.resetFailed -> "清空失败，请重试"
                state.hoveredAction == PalmAction.CLEAR_USER_DATA -> "清空前需再次确认"
                state.hoveredAction == PalmAction.DRAW_AREA -> "绘制时暂停，确认后在当前位置继续"
                else -> state.interactionHint
            }
            Ink.fitLine(c, hint, 92f, 36f, width - 108f, Ink.paint(18f, p.muted, true))
            Ink.line(c, 16f, 194f, width - 16f, p.line)
        }
        return true
    }

    fun drawButton(c: Canvas, action: PalmAction, state: VrPanelState, width: Float, height: Float): Boolean {
        val label = when {
            action == PalmAction.SETTINGS -> "设置"
            state.layout === PalmPanelLayout.settings -> when (action) {
                PalmAction.DRAW_AREA -> "绘制活动区"
                PalmAction.CLEAR_USER_DATA -> "清空用户数据"
                PalmAction.BACK -> "返回"
                else -> return false
            }
            state.layout === PalmPanelLayout.confirmClearUserData -> when (action) {
                PalmAction.BACK -> "取消"
                PalmAction.CONFIRM_CLEAR_USER_DATA -> "确认清空"
                else -> return false
            }
            else -> return false
        }
        val p = state.theme.palette
        val clearEntry = action == PalmAction.CLEAR_USER_DATA
        val danger = action == PalmAction.CONFIRM_CLEAR_USER_DATA
        val disabled = action in state.disabled
        val pressed = !disabled && action == state.pressedAction
        val selected = !disabled && action == state.hoveredAction
        val fill = when {
            disabled -> p.inset
            danger && pressed -> 0xff781522.toInt()
            danger && selected -> 0xffd32036.toInt()
            danger -> 0xffaa2031.toInt()
            pressed -> p.accent
            selected -> p.selected
            else -> p.raised
        }
        val foreground = when {
            disabled -> p.muted
            danger -> Color.WHITE
            pressed -> p.onAccent
            selected -> p.onSelected
            clearEntry -> if (state.theme == UiThemeMode.DARK) 0xffff9799.toInt() else 0xffa31d2b.toInt()
            else -> p.ink
        }
        val active = pressed || selected
        val border = when { active -> p.ink; clearEntry -> foreground; else -> p.line }
        Ink.button(c, width, height, fill, border, active)
        Ink.center(c, label, width * .5f, height * .5f,
            Ink.paint(if (clearEntry) 23f else 27f, foreground, bold = !clearEntry), width - 16f)
        return true
    }
}
