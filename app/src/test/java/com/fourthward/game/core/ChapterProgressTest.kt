package com.fourthward.game.core

import org.junit.Assert.*
import org.junit.Test

class ChapterProgressTest {
    private val levels = TutorialLevels.all()
    private val tutorials = listOf(0, 1, 2, 3, 4, 5, 10, 9)
    private val movementChallenges = listOf(6, 7, 8)
    private val foldChallenges = listOf(11, 12, 13)
    private fun ids(indices: List<Int>) = indices.map { levels[it].id }.toSet()

    @Test fun allEightTutorialsCanBeCompletedInOrderWithoutAnyChallenge() {
        val progress = LevelProgress.forLevels(levels)
        tutorials.forEachIndexed { order, index ->
            assertTrue(progress.isUnlocked(index))
            tutorials.drop(order + 1).forEach { assertFalse(progress.isUnlocked(it)) }
            assertTrue(progress.recordCompletion(index))
            assertTrue(movementChallenges.all { progress.isUnlocked(it) == (order >= 2) })
            assertEquals(order >= 6, progress.isUnlocked(11))
            assertFalse(progress.isUnlocked(12))
            assertFalse(progress.isUnlocked(13))
        }
        assertEquals(ids(tutorials), progress.completedIds)
        assertEquals(8, progress.completedCount)
        assertTrue(FourthwardGame(levels, progress).tutorialRouteComplete)
    }

    @Test fun optionalMovementChallengesUnlockTogetherAndCanBePlayedInAnyOrder() {
        val progress = LevelProgress.forLevels(levels, ids(tutorials.take(3)))
        assertTrue(progress.isUnlocked(3))
        assertTrue(movementChallenges.all(progress::isUnlocked))
        for (index in listOf(8, 6, 7)) {
            assertTrue(progress.recordCompletion(index))
            assertFalse(progress.isUnlocked(4))
            assertFalse(progress.isUnlocked(9))
            assertTrue(progress.isUnlocked(3))
        }
        assertTrue(progress.recordCompletion(3))
        assertTrue(progress.isUnlocked(4))
    }

    @Test fun allFourteenClearsRequireTheStoneGateEvenAfterTheFoldFinale() {
        val progress = LevelProgress.forLevels(levels, ids(tutorials.dropLast(1) + movementChallenges + foldChallenges))
        assertFalse(progress.allCompleted)
        assertEquals(13, progress.completedCount)
        assertTrue(progress.recordCompletion(9))
        assertTrue(progress.allCompleted)
        assertFalse(progress.recordCompletion(9))
    }

    @Test fun oldClearsRemainReplayableWithoutAllowingMissingTutorialsToBeSkipped() {
        val old = ids(listOf(0, 2, 5, 8, 11, 13))
        val progress = LevelProgress.forLevels(levels, old + "removed")
        assertEquals(old, progress.completedIds)
        listOf(0, 2, 5, 8, 11, 13).forEach { assertTrue(progress.isUnlocked(it)); assertTrue(progress.isCompleted(it)) }
        assertTrue(progress.isUnlocked(1))
        listOf(3, 4, 6, 7, 9, 10, 12).forEach { assertFalse(progress.isUnlocked(it)) }
        assertFalse(progress.recordCompletion(9))
        val reloaded = LevelProgress.forLevels(levels, progress.completedIds)
        assertEquals(progress.completedIds, reloaded.completedIds)
        assertFalse(reloaded.isUnlocked(12))
    }

    @Test fun oldRecognitionCompletionRequiresTheNewLessonBeforeEitherBranch() {
        val old = ids(tutorials.take(6))
        val progress = LevelProgress.forLevels(levels, old)
        assertEquals(old, progress.completedIds)
        assertTrue(progress.isUnlocked(10))
        assertFalse(progress.recordCompletion(9))
        assertFalse(progress.recordCompletion(11))
        assertTrue(progress.recordCompletion(10))
        assertTrue(progress.isUnlocked(9))
        assertTrue(progress.isUnlocked(11))
        assertFalse(progress.isUnlocked(12))
        assertTrue(movementChallenges.all(progress::isUnlocked))
        assertEquals(old + "fold-borrow", progress.completedIds)
    }

    @Test fun foldedBranchIsOrderedAndCanBeFinishedBeforeStoneGate() {
        val progress = LevelProgress.forLevels(levels, ids(tutorials.take(7)))
        for ((position, index) in foldChallenges.withIndex()) {
            assertTrue(progress.isUnlocked(9))
            foldChallenges.drop(position + 1).forEach { assertFalse(progress.recordCompletion(it)) }
            assertTrue(progress.recordCompletion(index))
        }
        assertTrue(progress.recordCompletion(9))
        assertTrue(FourthwardGame(levels, progress).tutorialRouteComplete)
    }

    @Test fun stoneClearsCanBeReplayedButDoNotReplaceTheNewLesson() {
        val old = ids(tutorials.filter { it != 10 })
        val progress = LevelProgress.forLevels(levels, old)
        val game = FourthwardGame(levels, progress)
        assertTrue(game.selectLevel(9))
        assertFalse(game.tutorialRouteComplete)
        assertFalse(game.selectLevel(12))
        assertFalse(game.selectLevel(11))
        assertTrue(progress.recordCompletion(10))
        assertTrue(game.tutorialRouteComplete)
        assertTrue(progress.isUnlocked(11))
        assertFalse(progress.isUnlocked(12))
    }

    @Test fun aSavedWellClearCannotSkipTheMissingBellBeforeTheFinale() {
        val progress = LevelProgress.forLevels(levels, ids(tutorials + 12))
        assertTrue(progress.isCompleted(12))
        assertTrue(progress.isUnlocked(12))
        assertFalse(progress.recordCompletion(13))
        assertTrue(progress.recordCompletion(11))
        assertTrue(progress.recordCompletion(13))
    }

    @Test fun nextFollowsTutorialsAcrossChaptersAndBranchesReturnToTheMap() {
        val game = FourthwardGame(levels, LevelProgress.forLevels(levels, levels.map { it.id }.toSet()))
        for ((index, next) in tutorials.zipWithNext()) {
            assertTrue(game.selectLevel(index))
            assertEquals(next, game.nextLevelIndex)
        }
        for (index in movementChallenges + foldChallenges + tutorials.last()) {
            assertTrue(game.selectLevel(index))
            assertNull(game.nextLevelIndex)
            assertFalse(game.nextLevel())
        }
    }

    @Test fun syntheticStandaloneChallengesAndEmptyCatalogsStillWork() {
        val challenge = levels[6]
        val progress = LevelProgress.forLevels(listOf(challenge))
        assertTrue(progress.isUnlocked(0))
        assertTrue(progress.recordCompletion(0))
        assertTrue(LevelProgress.requirementsForLevels(emptyList()).isEmpty())
        assertFalse(LevelProgress.forLevels(emptyList()).isUnlocked(0))
    }

    @Test fun oldSaveHolesDoNotAdvertiseAnUnavailableNextLessonOrFinishedMainline() {
        val progress = LevelProgress.forLevels(levels, ids(listOf(0, 2, 9)))
        val game = FourthwardGame(levels, progress)
        assertTrue(game.selectLevel(2))
        assertEquals(3, game.nextLevelIndex)
        assertFalse(game.nextLevelUnlocked)
        assertFalse(game.tutorialRouteComplete)
        assertTrue(game.selectLevel(9))
        assertFalse(game.tutorialRouteComplete)
        tutorials.forEach { assertTrue(progress.recordCompletion(it) || progress.isCompleted(it)) }
        assertTrue(game.tutorialRouteComplete)
        assertTrue(game.selectLevel(2))
        assertTrue(game.nextLevelUnlocked)
    }
}
