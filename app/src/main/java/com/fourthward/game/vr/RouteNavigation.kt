package com.fourthward.game.vr

import com.fourthward.game.core.FourthwardGame
import com.fourthward.game.core.LevelMapWindow
import com.fourthward.game.core.PalmAction
import com.fourthward.game.core.PalmPointerPosition

/** Historical clears and the current attempt are independent, including while replaying a level. */
internal fun FourthwardGame.returnsToAttempt(index: Int, welcome: Boolean): Boolean =
    !welcome && levelIndex == index && !completed

internal enum class RouteChoice { RETURN, ENTER, LOCKED }

internal fun FourthwardGame.chooseRouteCard(index: Int, welcome: Boolean): RouteChoice = when {
    returnsToAttempt(index, welcome) -> RouteChoice.RETURN
    selectLevel(index) -> RouteChoice.ENTER
    else -> RouteChoice.LOCKED
}

/** Inspect the physical location before atlas quantization. Disabled cards never get a click. */
internal fun LevelMapWindow.lockedPreview(pointer: PalmPointerPosition?, disabled: Set<PalmAction>): PalmAction? =
    pointer?.let { layout.hitTest(it.x, it.y) }?.takeIf { it in disabled && levelForAction(it) != null }

/** At an end stop, put focus on the remaining page control, never an accidental level entry. */
internal fun LevelMapWindow.focusAfterScroll(direction: Int, lastRow: Int): Int {
    val forward = firstRow == 0 || (direction > 0 && firstRow < lastRow)
    val action = when {
        lastRow == 0 -> PalmAction.SETTINGS
        forward -> PalmAction.NEXT_GROUP
        else -> PalmAction.PREVIOUS_GROUP
    }
    return layout.buttons.indexOfFirst { it.action == action }
}
