package com.fourthward.game.vr

import com.fourthward.game.core.FourthwardGame
import com.fourthward.game.core.LevelCatalog
import com.fourthward.game.core.LevelDependencyGraph
import com.fourthward.game.core.LevelProgress
import com.fourthward.game.core.PalmAction
import com.fourthward.game.core.PalmPointerPosition
import com.fourthward.game.core.TutorialLevels
import com.fourthward.game.core.walkFoldRoute
import org.junit.Assert.*
import org.junit.Test

class RouteNavigationTest {
    private val levels = TutorialLevels.all()
    private val fold = levels.indexOfFirst { it.fold != null }

    @Test fun currentCardKeepsPositionSliceAndLampsEvenOnAReplayAndRetryStillResets() {
        for (replay in listOf(false, true)) {
            val clears = LevelCatalog(levels).prerequisites(fold) + if (replay) setOf(levels[fold].id) else emptySet()
            val game = FourthwardGame(levels, LevelProgress.forLevels(levels, clears))
            assertEquals(RouteChoice.ENTER, game.chooseRouteCard(fold, welcome = true))
            game.walkFoldRoute("WAWWFDDQ")
            val before = game.frame
            val run = checkNotNull(game.foldRun)
            assertEquals(RouteChoice.RETURN, game.chooseRouteCard(fold, welcome = false))
            assertSame(before, game.frame)
            assertSame(run, game.foldRun)
            assertEquals(listOf("B"), game.foldRun!!.history)
            assertEquals(replay, game.progress.isCompleted(fold))
            game.retryAtCheckpoint()
            assertTrue(game.foldRun!!.history.isEmpty())
        }
    }

    @Test fun welcomeAndCompletedAttemptsCanStillStartAndReplay() {
        val game = FourthwardGame(listOf(levels[fold]))
        assertEquals(RouteChoice.ENTER, game.chooseRouteCard(0, welcome = true))
        game.walkFoldRoute("WAWWFDDQDFWAQDDSFSAA")
        assertTrue(game.completed)
        assertEquals(RouteChoice.ENTER, game.chooseRouteCard(0, welcome = false))
        assertFalse(game.completed)
        assertTrue(game.progress.isCompleted(0))
    }

    @Test fun lockedCardsExposePrerequisitesAcrossWindowsWithoutAllowingActivation() {
        val game = FourthwardGame(levels)
        val before = game.frame
        val graph = LevelDependencyGraph(levels)
        for (row in 0..graph.maxFirstRow) {
            val window = graph.window(row)
            val disabled = window.nodes.indices.filterNot { game.progress.isUnlocked(window.nodes[it].index) }
                .map { window.layout.buttons[it].action }.toSet() + PalmAction.PREVIOUS_GROUP
            window.layout.buttons.forEach { button ->
                val pointer = PalmPointerPosition((button.left + button.right) / 2, (button.top + button.bottom) / 2, 0.0)
                val index = window.levelForAction(button.action)
                if (index == null || game.progress.isUnlocked(index)) {
                    assertNull(window.lockedPreview(pointer, disabled))
                } else {
                    assertEquals(button.action, window.lockedPreview(pointer, disabled))
                    assertEquals(RouteChoice.LOCKED, game.chooseRouteCard(index, welcome = false))
                    assertSame(before, game.frame)
                }
            }
        }
    }
}
