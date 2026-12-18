package com.fourthward.game.core

import com.fourthward.game.core.SettingsMenu.Result
import org.junit.Assert.*
import org.junit.Test

class SettingsMenuTest {
    private val menu = SettingsMenu()
    private val root = PalmPanelLayout.settings
    private val confirm = PalmPanelLayout.confirmClearUserData
    private fun focused() = (menu.layout ?: PalmPanelLayout.game).buttons[menu.initialSelection].action

    @Test fun gameSettingsAndConfirmationKeepTheirOriginalFocusOrderAndOfferHome() {
        assertEquals(listOf(PalmAction.RESET_ANGLE, PalmAction.TOGGLE_REFERENCE, PalmAction.CONTEXT,
            PalmAction.LEVEL_LIST, PalmAction.TOGGLE_THEME, PalmAction.SETTINGS, PalmAction.HOME),
            PalmPanelLayout.game.buttons.map { it.action })
        assertEquals(listOf(PalmAction.DRAW_AREA, PalmAction.CLEAR_USER_DATA,
            PalmAction.BACK, PalmAction.HOME), root.buttons.map { it.action })
        assertEquals(listOf(PalmAction.BACK, PalmAction.CONFIRM_CLEAR_USER_DATA, PalmAction.HOME), confirm.buttons.map { it.action })
        assertEquals(listOf(PalmAction.DRAW_AREA), PalmPanelLayout.boundarySetup.buttons.map { it.action })
        assertTrue(PalmPanelLayout.lessonMenu.buttons.none { it.action == PalmAction.SETTINGS })
    }

    @Test fun neitherOpeningGestureCanLandOnTheNextDestructiveAction() {
        for (page in listOf(root, confirm)) {
            assertEquals(PalmPanelLayout.game.widthMeters, page.widthMeters, 1e-9)
            assertEquals(PalmPanelLayout.game.heightMeters, page.heightMeters, 1e-9)
            for (button in page.buttons) {
                assertTrue(button.width * page.widthMeters >= .04)
                assertTrue(button.height * page.heightMeters >= .04)
            }
        }
        val open = PalmPanelLayout.game.buttons.single { it.action == PalmAction.SETTINGS }
        val clear = root.buttons.single { it.action == PalmAction.CLEAR_USER_DATA }
        val erase = confirm.buttons.single { it.action == PalmAction.CONFIRM_CLEAR_USER_DATA }
        assertTrue((open.left - clear.right) * root.widthMeters >= .01)
        assertTrue((erase.left - clear.right) * root.widthMeters >= .01)
        assertEquals(PalmAction.BACK, confirm.hitTest((clear.left + clear.right) / 2, (clear.top + clear.bottom) / 2))
        assertNull(confirm.hitTest(.50, .80))
    }

    @Test fun childPagesReturnToTheirOpenerAndCancellationIsAlwaysSafeToRepeat() {
        assertNull(menu.layout)
        assertEquals(Result.PAGE_CHANGED, menu.handle(PalmAction.SETTINGS))
        assertSame(root, menu.layout)
        assertEquals(PalmAction.DRAW_AREA, focused())
        assertEquals(Result.DRAW_AREA, menu.handle(PalmAction.DRAW_AREA))
        assertEquals(PalmAction.DRAW_AREA, focused())
        assertEquals(Result.PAGE_CHANGED, menu.handle(PalmAction.CLEAR_USER_DATA))
        assertTrue(menu.confirming)
        assertSame(confirm, menu.layout)
        assertEquals(0, menu.initialSelection)
        assertEquals(PalmAction.BACK, focused())
        assertEquals(Result.PAGE_CHANGED, menu.handle(focused()))
        assertFalse(menu.confirming)
        assertSame(root, menu.layout)
        assertEquals(PalmAction.BACK, focused())
        assertEquals(Result.PAGE_CHANGED, menu.handle(focused()))
        assertFalse(menu.visible)
        assertEquals(PalmAction.SETTINGS, focused())
    }

    @Test fun staleActionsAndDismissedDialogsCannotClearData() {
        val erase = PalmAction.CONFIRM_CLEAR_USER_DATA
        assertEquals(Result.IGNORED, menu.handle(erase))
        assertEquals(Result.IGNORED, menu.handle(PalmAction.CLEAR_USER_DATA))
        menu.handle(PalmAction.SETTINGS)
        assertEquals(Result.IGNORED, menu.handle(erase))
        menu.handle(PalmAction.CLEAR_USER_DATA)
        for (stale in root.buttons.filter { it.action != PalmAction.BACK }) {
            assertEquals(Result.IGNORED, menu.handle(stale.action))
        }
        menu.close()
        assertEquals(Result.IGNORED, menu.handle(erase))
        menu.handle(PalmAction.SETTINGS)
        menu.handle(PalmAction.CLEAR_USER_DATA)
        assertEquals(Result.CLEAR_USER_DATA, menu.handle(erase))
        assertFalse(menu.visible)
        assertEquals(Result.IGNORED, menu.handle(erase))
    }

    @Test fun slidingAHeldFingerOntoConfirmNeedsWithdrawalAndAnotherPoke() {
        val poke = PalmPoke()
        fun sample(page: PalmPanelSpec, x: Double, z: Double) = poke.update(x, .78, z, true, .016, page).action
        assertNull(sample(root, .25, .045))
        assertNull(sample(root, .25, .004))
        assertEquals(PalmAction.CLEAR_USER_DATA, sample(root, .25, .04))
        assertNull(sample(confirm, .25, .004))
        repeat(90) { assertNull(sample(confirm, .75, .004)) }
        assertNull(sample(confirm, .75, .02))
        assertNull(sample(confirm, .75, .004))
        assertNull(sample(confirm, .75, .04))
        assertNull(sample(confirm, .75, .004))
        assertNull(sample(confirm, .75, .004))
        assertEquals(PalmAction.CONFIRM_CLEAR_USER_DATA, sample(confirm, .75, .04))
        assertNull(sample(confirm, .75, .04))
    }

    @Test fun controllerHoldCannotActivateTheReplacementPage() {
        val input = InputState().apply { setEnabled(true) }
        val down = InputControllerState(rightConnected = true, activate = true)
        fun commands(frame: Long, held: Boolean): List<InputCommand> {
            val now = frame * 16_000_000L
            input.controller(down.copy(activate = held), now)
            return input.frame(.016, now).commands
        }
        assertEquals(listOf(InputCommand.ACTIVATE_CONTROL), commands(0, true))
        input.clearForPageChange()
        for (frame in 1L..80L) assertTrue(commands(frame, true).isEmpty())
        assertTrue(commands(81, false).isEmpty())
        assertEquals(listOf(InputCommand.ACTIVATE_CONTROL), commands(82, true))
        assertTrue(commands(83, false).isEmpty())
    }
}
