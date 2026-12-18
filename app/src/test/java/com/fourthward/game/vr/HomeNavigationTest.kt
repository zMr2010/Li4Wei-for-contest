package com.fourthward.game.vr

import com.fourthward.game.core.FourthwardGame
import com.fourthward.game.core.LevelCatalog
import com.fourthward.game.core.LevelProgress
import com.fourthward.game.core.TutorialLevels
import com.fourthward.game.core.walkFoldRoute
import org.junit.Assert.*
import org.junit.Test

class HomeNavigationTest {
    private val levels = TutorialLevels.all()
    private val ids = levels.map { it.id }.toSet()
    private val catalog = LevelCatalog(levels)
    private val launch = LevelProgressStore.ResumeLevel(0, returning = false)

    @Test fun fullTutorialRouteAndObsoleteIdsDoNotCountAsAllLevels() {
        val tutorials = catalog.tutorialIndices.map { levels[it].id }.toSet()
        val progress = LevelProgress.forLevels(levels, tutorials + "removed")
        val home = HomeNavigation(launch, progress)
        assertTrue(FourthwardGame(levels, progress).tutorialRouteComplete)
        assertFalse(progress.allCompleted)
        assertFalse(home.heroAtLaunch)
        assertFalse(home.returnFromLevel(catalog.tutorialIndices.last(), completed = true))
        assertFalse(LevelProgress(emptyList()).allCompleted)
    }

    @Test fun everyPossibleLastGapCelebratesOnceAndReplayingAnyCardStaysSilent() {
        for (last in levels.indices) {
            val progress = LevelProgress.forLevels(levels, ids - levels[last].id + "obsolete")
            val home = HomeNavigation(launch, progress)
            assertFalse(home.heroAtLaunch)
            assertFalse(home.returnFromLevel(last, completed = false))
            assertTrue(progress.recordCompletion(last))
            assertTrue(home.victoryPending)
            assertTrue(home.returnFromLevel(last, completed = true))
            assertFalse(home.victoryPending)
            assertFalse(home.pausedAttempt)
            val code = catalog.levelCode(last)
            assertEquals("重玩 $code", home.label(code))
            for (again in levels.indices) {
                assertFalse(progress.recordCompletion(again))
                assertFalse(home.returnFromLevel(again, completed = true))
            }
        }
    }

    @Test fun liveHomeTracksTheLatestLevelAndKeepsEvenAReplayInProgress() {
        val progress = LevelProgress.forLevels(levels, ids)
        val home = HomeNavigation(launch, progress)
        val game = FourthwardGame(levels, progress)
        assertTrue(home.heroAtLaunch)
        assertFalse(home.victoryPending)
        val fold = levels.indexOfFirst { it.fold != null }
        game.selectLevel(fold)
        game.walkFoldRoute("WAWWFDDQ")
        val pose = game.frame
        assertFalse(home.returnFromLevel(game.levelIndex, game.completed))
        assertEquals(fold, home.index)
        assertTrue(home.pausedAttempt)
        assertEquals("继续 ${catalog.levelCode(fold)}", home.label(catalog.levelCode(fold)))
        assertEquals(RouteChoice.RETURN, game.chooseRouteCard(fold, welcome = !home.pausedAttempt))
        assertSame(pose, game.frame)
        assertEquals(listOf("B"), game.foldRun!!.history)
    }

    @Test fun launchAndContinueLabelsReflectWhetherThereIsASave() {
        val progress = LevelProgress.forLevels(levels)
        assertEquals("开始游戏", HomeNavigation(launch, progress).label("1-1"))
        assertEquals("继续 1-1", HomeNavigation(launch.copy(returning = true), progress).label("1-1"))
    }
}
